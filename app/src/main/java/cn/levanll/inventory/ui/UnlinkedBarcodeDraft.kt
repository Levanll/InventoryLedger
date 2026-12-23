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
    // Preserve all editable new-item content: name, spec, unit, quantity,
    // category, threshold and expiry details. Only leave the append association,
    // detach the barcode from this draft (not the database), and discard stale
    // transient UI choices. Block that original barcode for this form lifetime.
    return current.copy(
        existingItemId = null,
        barcode = null,
        nameConflict = null,
        blockedConflictBarcodes = current.blockedConflictBarcodes + expected.barcode.trim(),
        suggests = emptyList(),
        selectingSuggestion = false,
        scanSuggestion = null,
        dupPayload = null,
        expiryBatchConflict = false
    )
}

internal fun blocksConflictBarcode(current: InboundUiState, barcode: String?): Boolean =
    barcode != null && barcode.trim() in current.blockedConflictBarcodes
