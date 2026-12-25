package cn.levanll.inventory.ui

import cn.levanll.inventory.domain.Constants
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.knownInboundUnit

/** One duplicate receipt belongs to the exact submitted draft and form generation. */
class InboundDuplicateDecision internal constructor(
    internal val generation: Long,
    internal val revision: Long,
    internal val submitted: InboundUiState,
    internal val existingId: Long,
    internal val existingQty: Double,
    internal val stockUnit: String
) {
    internal val canAppend: Boolean get() = stockUnit == submitted.unit
}

/** Ignore only transient saving/duplicate receipt and read-only suggestion/category lists. */
internal fun InboundUiState.duplicateDraftKey(): InboundUiState = copy(
    suggests = emptyList(), allCats = emptyList(), saving = false, dupPayload = null,
    blockedConflictBarcodes = blockedConflictBarcodes.toSet()
)

private fun InboundUiState.duplicateDraftEligible(): Boolean =
    existingItemId == null && name.trim().isNotEmpty() && knownInboundUnit(unit) &&
        qty.isFinite() && qty > Constants.QTY_MIN && qty <= Constants.QTY_MAX &&
        parseLowThresholdDraft(lowThresholdText) != null && !blocksConflictBarcode(this, barcode) &&
        (!expiryEnabled || (productionDate != null && (shelfLifeDays ?: 0) > 0)) &&
        !initializing && openError == null && !selectingSuggestion && !showScanner &&
        !lookingUp && scanSuggestion == null && nameConflict == null && !expiryBatchConflict

internal fun duplicateDecision(
    generation: Long, revision: Long, submitted: InboundUiState, payload: Map<String, Any>
): InboundDuplicateDecision? {
    if (!submitted.duplicateDraftEligible()) return null
    val id = payload["existingId"] as? Long ?: return null
    val qty = payload["existingQty"] as? Double ?: return null
    val unit = payload["unit"] as? String ?: return null
    if (id <= 0L || !qty.isFinite() || !knownInboundUnit(unit)) return null
    return InboundDuplicateDecision(generation, revision, submitted.duplicateDraftKey(), id, qty, unit)
}

internal fun ownsDuplicateDecision(
    current: InboundUiState, generation: Long, revision: Long, displayed: InboundDuplicateDecision
): Boolean = current.dupPayload === displayed && displayed.generation == generation && displayed.revision == revision

internal fun canResolveDuplicate(
    current: InboundUiState, generation: Long, revision: Long, displayed: InboundDuplicateDecision
): Boolean = ownsDuplicateDecision(current, generation, revision, displayed) && !current.saving &&
    current.duplicateDraftEligible() && current.duplicateDraftKey() == displayed.submitted &&
    displayed.existingId > 0L && displayed.existingQty.isFinite() && knownInboundUnit(displayed.stockUnit)

internal enum class InboundDuplicateChoice { APPEND, SEPARATE }

/** Reserve the original manual draft; an append ID exists only in the immutable service input. */
internal class InboundDuplicateSubmission(
    val reservedDraft: InboundUiState,
    val targetId: Long?,
    val allowCreateSpec: Boolean
)

/** Prepare only the exact displayed decision; never bind the screen or use a suggestion fallback. */
internal fun prepareDuplicateSubmission(
    current: InboundUiState, generation: Long, revision: Long, displayed: InboundDuplicateDecision,
    choice: InboundDuplicateChoice
): InboundDuplicateSubmission? {
    if (!canResolveDuplicate(current, generation, revision, displayed)) return null
    if (choice == InboundDuplicateChoice.APPEND && !displayed.canAppend) return null
    return InboundDuplicateSubmission(
        reservedDraft = current.copy(dupPayload = null),
        targetId = if (choice == InboundDuplicateChoice.APPEND) displayed.existingId else null,
        allowCreateSpec = choice == InboundDuplicateChoice.SEPARATE
    )
}

internal fun prepareInboundServiceInput(
    draft: InboundUiState, duplicate: InboundDuplicateSubmission?
): InboundInput? {
    if (duplicate != null && (draft !== duplicate.reservedDraft || draft.existingItemId != null ||
            draft.dupPayload != null || (duplicate.targetId == null) != duplicate.allowCreateSpec ||
            (duplicate.targetId != null && duplicate.targetId <= 0L))) return null
    val target = if (duplicate == null) draft.existingItemId else duplicate.targetId
    val threshold = if (target != null) 0.0 else parseLowThresholdDraft(draft.lowThresholdText) ?: return null
    return InboundInput(
        name = draft.name, spec = draft.spec, unit = draft.unit, qty = draft.qty,
        categoryId = draft.categoryId, lowThreshold = threshold,
        existingItemId = target, allowCreateSpec = duplicate?.allowCreateSpec ?: false,
        barcode = draft.barcode, expiryEnabled = draft.expiryEnabled,
        productionDate = draft.productionDate, shelfLifeDays = draft.shelfLifeDays,
        blockedConflictBarcodes = draft.blockedConflictBarcodes.toSet()
    )
}

/** Main-owner publication: an actual relevant change invalidates even a later equal-looking draft. */
internal data class InboundDraftPublication(val state: InboundUiState, val revision: Long)
internal fun prepareInboundDraftPublication(
    current: InboundUiState, next: InboundUiState, revision: Long
): InboundDraftPublication {
    if (current.duplicateDraftKey() == next.duplicateDraftKey()) {
        return InboundDraftPublication(next, revision)
    }
    return InboundDraftPublication(
        if (next.dupPayload != null) next.copy(dupPayload = null) else next,
        revision + 1
    )
}

internal fun ownsDuplicateDispatch(
    current: InboundUiState, submitted: InboundUiState,
    currentForm: Long, submittedForm: Long, currentRevision: Long, submittedRevision: Long,
    currentSubmit: Long, submittedSubmit: Long
): Boolean = currentForm == submittedForm && currentRevision == submittedRevision &&
    currentSubmit == submittedSubmit && current.saving && current.dupPayload == null &&
    current.duplicateDraftKey() == submitted
