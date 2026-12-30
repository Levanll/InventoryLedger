package cn.levanll.inventory.ui

import cn.levanll.inventory.data.dao.ItemWithCategory
import org.junit.Assert.*
import org.junit.Test

class LaunchExpiryClaimTest {
    private val expired = ItemWithCategory(
        id = 9, name = "Synthetic expired", spec = "", unit = "件",
        barcode = null, categoryId = null, quantity = 1.0, lowThreshold = 2.0,
        imageUri = null, note = null, createdAt = 1, updatedAt = 1,
        catL1 = null, catL2 = null, catL3 = null, catL1Id = null, catL2Id = null,
        expiryEnabled = true, productionDate = 1, shelfLifeDays = 1, expiryAt = 86_400_001,
        daysLeft = -1
    )

    @Test fun pendingAndUnknownEmptyCannotAdmitRestock() {
        val initial = InventoryUiState()
        assertEquals(LaunchExpiryDecision.PENDING, initial.launchExpiryDecision)
        assertFalse(initial.expiredDialogShown)
        assertFalse(initial.allowsRestockAfterExpiry)
        assertFalse(initial.copy(expiredDialogShown = true).allowsRestockAfterExpiry)
        assertFalse(initial.copy(launchExpiryDecision = LaunchExpiryDecision.RESOLVED).allowsRestockAfterExpiry)
    }

    @Test fun oneOwnerAndSuccessfulEmptyUpdatePreservesFreshState() {
        val claim = LaunchExpiryClaim()
        val owner = requireNotNull(claim.claim())
        assertNull(claim.claim())
        val newest = InventoryUiState(keyword = "fresh", selectedCat = 8, totalQty = 4.0)
        assertNull(claim.resolved(Any(), true, newest, emptyList()))
        assertNull(claim.resolved(owner, false, newest, emptyList()))
        val result = requireNotNull(claim.resolved(owner, true, newest, emptyList()))
        assertEquals(newest.copy(expiredDialogShown = true, launchExpiryDecision = LaunchExpiryDecision.RESOLVED), result)
        assertTrue(result.allowsRestockAfterExpiry)
        assertNull(claim.claim())
        assertNull(claim.resolved(owner, true, result, listOf(expired)))
        assertNull(claim.unavailable(owner, true, result))
    }

    @Test fun realNonemptyDecisionBlocksUntilOriginalDismissOnlyClearsList() {
        val claim = LaunchExpiryClaim()
        val owner = requireNotNull(claim.claim())
        val result = requireNotNull(claim.resolved(owner, true, InventoryUiState(), listOf(expired)))
        assertEquals(listOf(expired), result.expiredOnLaunch)
        assertTrue(result.expiredDialogShown)
        assertEquals(LaunchExpiryDecision.RESOLVED, result.launchExpiryDecision)
        assertFalse(result.allowsRestockAfterExpiry)
        // Model the existing dismissExpiredDialog's one-field copy only.
        val dismissed = result.copy(expiredOnLaunch = emptyList())
        assertTrue(dismissed.allowsRestockAfterExpiry)
        assertTrue(dismissed.expiredDialogShown)
        assertNull(claim.claim())
        assertNull(claim.resolved(owner, true, dismissed, listOf(expired)))
    }

    @Test fun failureClosedAndNoRetryOrStaleOverwrite() {
        val claim = LaunchExpiryClaim()
        val owner = requireNotNull(claim.claim())
        val newest = InventoryUiState(keyword = "retained", usedUpExpanded = true)
        assertNull(claim.unavailable(owner, false, newest))
        assertNull(claim.unavailable(Any(), true, newest))
        val result = requireNotNull(claim.unavailable(owner, true, newest))
        assertEquals(newest.copy(launchExpiryDecision = LaunchExpiryDecision.UNAVAILABLE), result)
        assertFalse(result.expiredDialogShown)
        assertFalse(result.allowsRestockAfterExpiry)
        assertFalse(result.copy(expiredOnLaunch = emptyList()).allowsRestockAfterExpiry)
        assertNull(claim.resolved(owner, true, result, emptyList()))
        assertNull(claim.claim())
    }

    @Test fun failureNeverClearsExistingChoice() {
        val claim = LaunchExpiryClaim()
        val owner = requireNotNull(claim.claim())
        // Defensive invariant for any pending snapshot with a nonempty existing list.
        val current = InventoryUiState(expiredOnLaunch = listOf(expired))
        val failed = requireNotNull(claim.unavailable(owner, true, current))
        assertEquals(listOf(expired), failed.expiredOnLaunch)
        assertFalse(failed.expiredDialogShown)
        assertFalse(failed.allowsRestockAfterExpiry)
    }
}
