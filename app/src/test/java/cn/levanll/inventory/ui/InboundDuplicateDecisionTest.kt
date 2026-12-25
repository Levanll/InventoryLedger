package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.Constants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test

class InboundDuplicateDecisionTest {
    private val draft = InboundUiState(name = "Synthetic", spec = "Spec", unit = "瓶", qty = 2.0,
        categoryId = 3L, lowThresholdText = "1", expiryEnabled = true,
        productionDate = 1760000000000L, shelfLifeDays = 30)
    private fun payload(unit: String = "克", id: Any = 7L, qty: Any = 500.0) =
        mapOf("existingId" to id, "existingQty" to qty, "unit" to unit)
    private fun decision(d: InboundUiState = draft, unit: String = "克", generation: Long = 1L,
                         revision: Long = 2L) =
        requireNotNull(duplicateDecision(generation, revision, d, payload(unit)))

    @Test fun mismatchNeverPreparesAppendButExplicitSeparateKeepsDraft() {
        val d = decision()
        val current = draft.copy(dupPayload = d)
        assertFalse(d.canAppend)
        assertNull(prepareDuplicateSubmission(current, 1L, 2L, d, InboundDuplicateChoice.APPEND))
        val separate = requireNotNull(prepareDuplicateSubmission(current, 1L, 2L, d, InboundDuplicateChoice.SEPARATE))
        assertEquals(draft, separate.reservedDraft)
        assertNull(separate.targetId)
        assertTrue(separate.allowCreateSpec)
        val input = requireNotNull(prepareInboundServiceInput(separate.reservedDraft, separate))
        assertNull(input.existingItemId)
        assertTrue(input.allowCreateSpec)
        assertEquals(2.0, input.qty, 0.0)
        assertEquals("瓶", input.unit)
    }

    @Test fun sameExactCanonicalUnitUsesOnlyDisplayedId() {
        for (unit in Constants.UNITS) {
            val original = draft.copy(unit = unit)
            val d = decision(original, unit)
            assertTrue(d.canAppend)
            val prepared = requireNotNull(prepareDuplicateSubmission(
                original.copy(dupPayload = d), 1L, 2L, d, InboundDuplicateChoice.APPEND))
            assertEquals(original, prepared.reservedDraft)
            assertNull(prepared.reservedDraft.existingItemId)
            assertEquals(7L, prepared.targetId)
            val input = requireNotNull(prepareInboundServiceInput(prepared.reservedDraft, prepared))
            assertEquals(7L, input.existingItemId)
            assertFalse(input.allowCreateSpec)
            assertEquals(unit, input.unit)
        }
        assertFalse(decision(draft.copy(unit = "件"), "个").canAppend)
    }

    @Test fun malformedReceiptOrDraftNeverAuthorizesSeparate() {
        for (bad in listOf(payload(id = 7), payload(id = 7.0), payload(id = 0L),
            payload(qty = 500), payload(qty = Double.NaN), payload(qty = Double.POSITIVE_INFINITY),
            payload(unit = ""), payload(unit = "克 "), payload(unit = "ml"), emptyMap())) {
            assertNull(duplicateDecision(1L, 2L, draft, bad))
        }
        for (bad in listOf(draft.copy(unit = "ml"), draft.copy(qty = Double.NaN), draft.copy(qty = 0.0),
            draft.copy(qty = Constants.QTY_MAX + 1), draft.copy(lowThresholdText = "bad"),
            draft.copy(productionDate = null), draft.copy(existingItemId = 7L))) {
            assertNull(duplicateDecision(1L, 2L, bad, payload()))
        }
    }

    @Test fun previousEqualDecisionAndFormGenerationCannotActOrDismiss() {
        val a = decision()
        val b = decision()
        val current = draft.copy(dupPayload = b)
        assertNotSame(a, b)
        assertFalse(ownsDuplicateDecision(current, 1L, 2L, a))
        assertNull(prepareDuplicateSubmission(current, 1L, 2L, a, InboundDuplicateChoice.SEPARATE))
        assertFalse(ownsDuplicateDecision(current, 2L, 2L, b))
        assertFalse(ownsDuplicateDecision(current, 1L, 3L, b))
        assertTrue(ownsDuplicateDecision(current, 1L, 2L, b))
    }

    @Test fun everyRelevantDraftChangeOrCompetingControlRefusesOldReceipt() {
        val d = decision()
        val current = draft.copy(dupPayload = d)
        for (changed in listOf(current.copy(name = "B"), current.copy(spec = "B"), current.copy(qty = 3.0),
            current.copy(unit = "盒"), current.copy(categoryId = 4L), current.copy(lowThresholdText = "2"),
            current.copy(expiryEnabled = false), current.copy(shelfLifeDays = 31), current.copy(barcode = "001"),
            current.copy(blockedConflictBarcodes = setOf("001")), current.copy(saving = true),
            current.copy(showScanner = true), current.copy(lookingUp = true), current.copy(selectingSuggestion = true),
            current.copy(expiryBatchConflict = true), current.copy(nameConflict = BarcodeConflictState("001","A","B",7L)),
            current.copy(initializing = true), current.copy(openError = InboundOpenError.READ_FAILED))) {
            assertNull(prepareDuplicateSubmission(changed, 1L, 2L, d, InboundDuplicateChoice.SEPARATE))
        }
    }

    @Test fun relevantPublicationInvalidatesOldAThroughBAndBackToA() {
        val a = decision()
        val current = draft.copy(dupPayload = a)
        val b = prepareInboundDraftPublication(current, current.copy(qty = 3.0), 2L)
        assertNull(b.state.dupPayload)
        assertEquals(3L, b.revision)
        val back = prepareInboundDraftPublication(b.state, draft, b.revision)
        assertEquals(4L, back.revision)
        assertEquals(draft, back.state)
        assertNull(prepareDuplicateSubmission(back.state.copy(dupPayload = a), 1L, back.revision,
            a, InboundDuplicateChoice.SEPARATE))
    }

    @Test fun savingAndReceiptOnlyPublicationKeepsRevisionAndExactOwner() {
        val d = decision()
        val loading = draft.copy(saving = true)
        val receipt = prepareInboundDraftPublication(loading, loading.copy(dupPayload = d), 2L)
        assertEquals(2L, receipt.revision)
        val ready = prepareInboundDraftPublication(receipt.state, receipt.state.copy(saving = false), receipt.revision)
        assertEquals(2L, ready.revision)
        assertSame(d, ready.state.dupPayload)
        assertTrue(canResolveDuplicate(ready.state, 1L, 2L, d))
    }

    @Test fun atomicAdmissionRejectsSynchronousReentrantDifferentOrEqualLookingDraft() {
        val original = draft.copy(unit = "克")
        val d = decision(original)
        val shown = original.copy(dupPayload = d)
        val prepared = requireNotNull(prepareDuplicateSubmission(shown, 1L, 2L, d, InboundDuplicateChoice.APPEND))
        val state = MutableStateFlow(shown)
        var revision = 2L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        fun publish(next: InboundUiState) {
            val p = prepareInboundDraftPublication(state.value, next, revision)
            revision = p.revision
            state.value = p.state
        }
        val reserved = prepared.reservedDraft
        val acceptedInput = requireNotNull(prepareInboundServiceInput(reserved, prepared))
        val expected = prepareInboundDraftPublication(shown, reserved.copy(saving = true), revision).revision
        try {
            scope.launch {
                state.collect { s ->
                    if (s.saving && s.existingItemId == null && revision == expected) {
                        publish(s.copy(qty = 3.0))
                        publish(s)
                    }
                }
            }
            publish(reserved.copy(saving = true))
            assertEquals(reserved.copy(saving = true), state.value)
            assertTrue(revision > expected)
            assertFalse(ownsDuplicateDispatch(state.value, reserved.duplicateDraftKey(), 1L, 1L,
                revision, expected, 8L, 8L))
            publish(state.value.copy(saving = false))
            assertNull(state.value.existingItemId)
            assertNull(state.value.dupPayload)
            val ordinary = requireNotNull(prepareInboundServiceInput(state.value, null))
            assertNull(ordinary.existingItemId)
            assertFalse(ordinary.allowCreateSpec)
            // A normal Save now re-enters the name/spec duplicate check, not the append branch.
            assertEquals(7L, acceptedInput.existingItemId)
            assertFalse(acceptedInput.allowCreateSpec)
        } finally { scope.cancel() }
    }

    @Test fun queuedRejectedReservationCannotLeakTargetAndFreshSaveIsOrdinary() {
        val original = draft.copy(unit = "克")
        val d = decision(original)
        val shown = original.copy(dupPayload = d)
        val prepared = requireNotNull(prepareDuplicateSubmission(shown, 1L, 2L, d, InboundDuplicateChoice.APPEND))
        val reserved = prepared.reservedDraft
        var publication = prepareInboundDraftPublication(shown, reserved.copy(saving = true), 2L)
        val expected = publication.revision
        var dispatched = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val job = scope.launch(start = CoroutineStart.LAZY) {
                if (ownsDuplicateDispatch(publication.state, reserved.duplicateDraftKey(), 1L, 1L,
                        publication.revision, expected, 8L, 8L)) dispatched++
            }
            publication = prepareInboundDraftPublication(publication.state, publication.state.copy(qty = 4.0), publication.revision)
            job.start()
            assertTrue(job.isCompleted)
            assertEquals(0, dispatched)
            publication = prepareInboundDraftPublication(publication.state, publication.state.copy(saving = false), publication.revision)
            assertNull(publication.state.existingItemId)
            assertEquals(4.0, publication.state.qty, 0.0)
            val ordinary = requireNotNull(prepareInboundServiceInput(publication.state, null))
            assertNull(ordinary.existingItemId)
            assertFalse(ordinary.allowCreateSpec)
            assertEquals(4.0, ordinary.qty, 0.0)
        } finally { scope.cancel() }
    }

    @Test fun acceptedBoundaryUsesExactImmutableInputAndDoesNotAttachDraft() {
        val original = draft.copy(unit = "克")
        val displayed = decision(original)
        val current = original.copy(dupPayload = displayed)
        val prepared = requireNotNull(prepareDuplicateSubmission(current, 1L, 2L, displayed, InboundDuplicateChoice.APPEND))
        val input = requireNotNull(prepareInboundServiceInput(prepared.reservedDraft, prepared))
        val reserved = prepareInboundDraftPublication(current, prepared.reservedDraft.copy(saving = true), 2L)
        assertTrue(ownsDuplicateDispatch(reserved.state, prepared.reservedDraft.duplicateDraftKey(),
            1L, 1L, reserved.revision, 2L, 8L, 8L))
        assertNull(reserved.state.existingItemId)
        assertEquals(7L, input.existingItemId)
        assertEquals(2.0, input.qty, 0.0)
        assertFalse(input.allowCreateSpec)
        val newer = prepareInboundDraftPublication(reserved.state, reserved.state.copy(qty = 9.0), reserved.revision)
        assertNull(newer.state.existingItemId)
        assertEquals(7L, input.existingItemId)
        assertEquals(2.0, input.qty, 0.0)
    }

    @Test fun exactPreparedDispatchAndTicketAreRequired() {
        val prepared = draft
        val shown = prepared.copy(saving = true)
        fun owns(s: InboundUiState, f: Long = 1L, r: Long = 3L, t: Long = 8L) =
            ownsDuplicateDispatch(s, prepared.duplicateDraftKey(), f, 1L, r, 3L, t, 8L)
        assertTrue(owns(shown))
        assertFalse(owns(shown, f = 2L))
        assertFalse(owns(shown, r = 4L))
        assertFalse(owns(shown, t = 9L))
        assertFalse(owns(shown.copy(qty = 3.0)))
        assertFalse(owns(shown.copy(saving = false)))
    }
}
