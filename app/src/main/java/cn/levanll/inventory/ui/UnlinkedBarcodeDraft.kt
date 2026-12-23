package cn.levanll.inventory.ui

/** This pure transition must not change a persisted item or barcode memo. */
internal fun stageUnlinkedBarcodeDraft(
    current: InboundUiState,
    expected: BarcodeConflictState
): InboundUiState? {
    if (current.nameConflict !== expected || current.existingItemId != expected.oldItemId ||
        current.barcode != expected.barcode || current.name.trim() != expected.newName ||
        expected.oldItemId <= 0L || expected.barcode.isBlank() || expected.newName.isBlank() ||
        current.initializing || current.openError != null || current.saving || current.lookingUp ||
        current.showScanner || current.selectingSuggestion) return null
    return unlinkDraft(current, expected.barcode)
}

internal fun canExitAppendMode(current: InboundUiState): Boolean =
    (current.existingItemId ?: 0L) > 0L &&
        !current.initializing && current.openError == null && !current.saving && !current.lookingUp &&
        !current.showScanner && !current.selectingSuggestion && current.nameConflict == null &&
        current.dupPayload == null && !current.expiryBatchConflict

/** The attachment control must belong to the exact currently displayed state. */
internal fun stageExitAppendMode(current: InboundUiState, displayed: InboundUiState): InboundUiState? {
    if (current !== displayed || !canExitAppendMode(current)) return null
    // Preserve the ordinary barcode-less reset behavior.
    val barcode = current.barcode
    if (barcode == null) return current.copy(existingItemId = null, spec = "", qty = 1.0,
        selectingSuggestion = false)
    return unlinkDraft(current, barcode)
}

private fun unlinkDraft(current: InboundUiState, barcode: String): InboundUiState {
    // Preserve all editable new-item content: name, spec, unit, quantity,
    // category, threshold and expiry details. Only leave the append association,
    // detach the barcode from this draft (not the database), and discard stale
    // transient UI choices. Block that original barcode for this form lifetime.
    val blocked = barcode.trim().takeIf { it.isNotEmpty() }?.let {
        current.blockedConflictBarcodes + it
    } ?: current.blockedConflictBarcodes
    return current.copy(
        existingItemId = null,
        barcode = null,
        nameConflict = null,
        blockedConflictBarcodes = blocked,
        suggests = emptyList(),
        selectingSuggestion = false,
        scanSuggestion = null,
        dupPayload = null,
        expiryBatchConflict = false
    )
}

internal fun blocksConflictBarcode(current: InboundUiState, barcode: String?): Boolean =
    barcode != null && barcode.trim() in current.blockedConflictBarcodes

/** Only the exact currently displayed conflict can authorize a sibling action. */
internal fun ownsBarcodeConflict(current: InboundUiState, expected: BarcodeConflictState,
                                 allowSaving: Boolean = false): Boolean =
    current.nameConflict === expected && current.existingItemId == expected.oldItemId &&
        current.barcode == expected.barcode && current.name.trim() == expected.newName &&
        expected.oldItemId > 0L && expected.barcode.isNotBlank() && expected.newName.isNotBlank() &&
        !current.initializing && current.openError == null && (!current.saving || allowSaving) &&
        !current.lookingUp && !current.showScanner && !current.selectingSuggestion

internal fun stageKeepOldBarcodeName(current: InboundUiState, expected: BarcodeConflictState): InboundUiState? {
    if (!ownsBarcodeConflict(current, expected)) return null
    // Dismiss/keep old must restore the displayed original name. Dropping
    // the dialog alone would let an unresolved draft save with a new name.
    return current.copy(name = expected.oldName, nameConflict = null)
}
