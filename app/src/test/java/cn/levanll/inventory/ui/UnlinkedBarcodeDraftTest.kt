package cn.levanll.inventory.ui

import org.junit.Assert.*
import org.junit.Test

class UnlinkedBarcodeDraftTest {
    private fun conflict(barcode: String = "QA-OLD") =
        BarcodeConflictState(barcode, "Synthetic old name", "Synthetic new name", 101L)

    private fun testDuplicate() = InboundDuplicateDecision(1L, 1L, InboundUiState(), 99L, 1.0, "件")

    private fun state(c: BarcodeConflictState) = InboundUiState(
        name = "  ${c.newName}  ",
        spec = "Synthetic typed spec",
        unit = "克",
        qty = 2.5,
        categoryId = 9L,
        categoryPath = "Synthetic category",
        needConfirm = true,
        existingItemId = c.oldItemId,
        lowThresholdText = "3.5",
        barcode = c.barcode,
        expiryEnabled = true,
        productionDate = 1760000000000L,
        shelfLifeDays = 42,
        nameConflict = c,
        dupPayload = testDuplicate(),
        expiryBatchConflict = true
    )

    @Test fun choosingDifferentItemClearsOnlyDraftAssociationAndPreservesTypedContent() {
        val c = conflict()
        val original = state(c)
        val next = requireNotNull(stageUnlinkedBarcodeDraft(original, c))
        assertEquals(original.name, next.name)
        assertEquals(original.spec, next.spec)
        assertEquals(original.unit, next.unit)
        assertEquals(original.qty, next.qty, 0.0)
        assertEquals(original.categoryId, next.categoryId)
        assertEquals(original.categoryPath, next.categoryPath)
        assertEquals(original.needConfirm, next.needConfirm)
        assertEquals(original.lowThresholdText, next.lowThresholdText)
        assertEquals(original.expiryEnabled, next.expiryEnabled)
        assertEquals(original.productionDate, next.productionDate)
        assertEquals(original.shelfLifeDays, next.shelfLifeDays)
        assertNull(next.existingItemId)
        assertNull(next.barcode)
        assertNull(next.nameConflict)
        assertNull(next.dupPayload)
        assertFalse(next.expiryBatchConflict)
        assertEquals(setOf("QA-OLD"), next.blockedConflictBarcodes)
        // The immutable original object is unchanged. This transition does not
        // instantiate a service or modify a database item/memo/cache.
        assertEquals(101L, original.existingItemId)
        assertEquals("QA-OLD", original.barcode)
        assertSame(c, original.nameConflict)
        assertTrue(original.blockedConflictBarcodes.isEmpty())
    }

    @Test fun staleDialogFromEarlierFormCannotChangeEqualLookingNewForm() {
        val c = conflict()
        val later = c.copy()
        assertEquals(c, later)
        assertNotSame(c, later)
        assertNull(stageUnlinkedBarcodeDraft(state(later), c))
        assertNull(stageUnlinkedBarcodeDraft(InboundUiState(), c))
        val next = requireNotNull(stageUnlinkedBarcodeDraft(state(c), c))
        assertNull(stageUnlinkedBarcodeDraft(next, c))
    }

    @Test fun sourceMismatchOrBusyFormRefusesTransition() {
        val c = conflict()
        val original = state(c)
        for (other in listOf(
            original.copy(existingItemId = 102L),
            original.copy(barcode = "OTHER"),
            original.copy(name = "Other"),
            original.copy(initializing = true),
            original.copy(openError = InboundOpenError.READ_FAILED),
            original.copy(saving = true),
            original.copy(lookingUp = true),
            original.copy(showScanner = true),
            original.copy(selectingSuggestion = true)
        )) assertNull(stageUnlinkedBarcodeDraft(other, c))
    }

    @Test fun blockedOriginalCodeCannotBeSilentlyReattachedWithinForm() {
        val c = conflict(" QA-OLD ")
        val next = requireNotNull(stageUnlinkedBarcodeDraft(state(c), c))
        assertTrue(blocksConflictBarcode(next, "QA-OLD"))
        assertTrue(blocksConflictBarcode(next, " QA-OLD "))
        assertFalse(blocksConflictBarcode(next, null))
        assertFalse(blocksConflictBarcode(next, "QA-NEW"))
        assertFalse(blocksConflictBarcode(next, "qa-old"))
        // A different conflicted code can be declined later in the same form.
        val second = conflict("QA-SECOND")
        val other = requireNotNull(stageUnlinkedBarcodeDraft(
            state(second).copy(blockedConflictBarcodes = next.blockedConflictBarcodes), second))
        assertTrue(blocksConflictBarcode(other, "QA-OLD"))
        assertTrue(blocksConflictBarcode(other, "QA-SECOND"))
        // A new/closed form is a separate, normal stock-entry flow.
        assertFalse(blocksConflictBarcode(InboundUiState(), "QA-OLD"))
    }

    @Test fun createNewFromBarcodeAttachmentKeepsTypedFieldsWithoutOldCode() {
        val original = state(conflict(" QA-OLD ")).copy(nameConflict = null, dupPayload = null,
            expiryBatchConflict = false, blockedConflictBarcodes = setOf("EARLIER"))
        assertTrue(canExitAppendMode(original))
        val next = requireNotNull(stageExitAppendMode(original, original))
        assertEquals(original.copy(existingItemId = null, barcode = null,
            blockedConflictBarcodes = setOf("EARLIER", "QA-OLD"), suggests = emptyList(),
            scanSuggestion = null), next)
        assertTrue(blocksConflictBarcode(next, "QA-OLD"))
        assertEquals(" QA-OLD ", original.barcode)
        assertEquals(101L, original.existingItemId)
        assertNull(stageExitAppendMode(next, original))
    }

    @Test fun createNewCannotActOnStaleEqualOrBusyAttachment() {
        val original = state(conflict()).copy(nameConflict = null, dupPayload = null, expiryBatchConflict = false)
        val equalLookingNewForm = original.copy()
        assertEquals(original, equalLookingNewForm)
        assertNotSame(original, equalLookingNewForm)
        assertNull(stageExitAppendMode(equalLookingNewForm, original))
        assertNull(stageExitAppendMode(original.copy(qty = 6.0), original))
        for (busy in listOf(
            original.copy(existingItemId = null), original.copy(existingItemId = 0L),
            original.copy(initializing = true), original.copy(openError = InboundOpenError.READ_FAILED),
            original.copy(saving = true), original.copy(lookingUp = true),
            original.copy(showScanner = true), original.copy(selectingSuggestion = true),
            original.copy(nameConflict = conflict()), original.copy(dupPayload = testDuplicate()),
            original.copy(expiryBatchConflict = true)
        )) {
            assertFalse(canExitAppendMode(busy))
            assertNull(stageExitAppendMode(busy, busy))
        }
    }

    @Test fun ordinaryNoCodeCreateNewRetainsExistingResetBehavior() {
        val original = state(conflict()).copy(barcode = null, nameConflict = null, dupPayload = null,
            expiryBatchConflict = false)
        assertEquals(original.copy(existingItemId = null, spec = "", qty = 1.0, selectingSuggestion = false),
            stageExitAppendMode(original, original))
    }

    @Test fun malformedBlankStoredCodeIsNotCopiedToNewDraftOrBlockedSet() {
        val original = state(conflict()).copy(barcode = "  ", nameConflict = null,
            dupPayload = null, expiryBatchConflict = false)
        val next = requireNotNull(stageExitAppendMode(original, original))
        assertNull(next.barcode)
        assertNull(next.existingItemId)
        assertTrue(next.blockedConflictBarcodes.isEmpty())
        assertEquals(original.spec, next.spec)
        assertEquals(original.qty, next.qty, 0.0)
    }

    @Test fun keepOldAndDismissRestoreDisplayedOriginalNameRatherThanDropConflict() {
        val c = conflict()
        val original = state(c)
        assertTrue(ownsBarcodeConflict(original, c))
        val kept = requireNotNull(stageKeepOldBarcodeName(original, c))
        assertEquals(original.copy(name = c.oldName, nameConflict = null), kept)
        assertEquals(c.oldItemId, kept.existingItemId)
        assertEquals(c.barcode, kept.barcode)
        assertTrue(kept.blockedConflictBarcodes.isEmpty())
    }

    @Test fun staleConflictSiblingAndBusyOperationCannotResolveCurrentDialog() {
        val c = conflict()
        val later = c.copy()
        val current = state(later)
        assertEquals(c, later)
        assertNotSame(c, later)
        assertFalse(ownsBarcodeConflict(current, c))
        assertNull(stageKeepOldBarcodeName(current, c))
        for (other in listOf(
            current.copy(existingItemId = 102L), current.copy(barcode = "OTHER"),
            current.copy(name = "Other"), current.copy(initializing = true),
            current.copy(openError = InboundOpenError.BARCODE_REOPEN_REQUIRED),
            current.copy(lookingUp = true), current.copy(showScanner = true),
            current.copy(selectingSuggestion = true)
        )) {
            assertFalse(ownsBarcodeConflict(other, later))
            assertNull(stageKeepOldBarcodeName(other, later))
        }
        val busy = current.copy(saving = true)
        assertFalse(ownsBarcodeConflict(busy, later))
        assertNull(stageKeepOldBarcodeName(busy, later))
        assertNull(stageUnlinkedBarcodeDraft(busy, later))
        assertTrue(ownsBarcodeConflict(busy, later, allowSaving = true))
        assertFalse(ownsBarcodeConflict(busy, c, allowSaving = true))
    }
}
