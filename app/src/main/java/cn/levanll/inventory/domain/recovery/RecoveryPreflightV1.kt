package cn.levanll.inventory.domain.recovery

import java.util.Collections

/**
 * Fixed report vocabulary from scripts/inventory_recovery_contract.py.
 * Names and details from a document never become report keys or values.
 */
internal enum class RecoveryPreflightFinding(val code: String) {
    CATEGORY_DEPTH_MISMATCH("category_depth_mismatch"),
    STALE_ITEM_CATEGORY("stale_item_category"),
    STALE_CATEGORY_RULE_CATEGORY("stale_category_rule_category"),
    STALE_BARCODE_MEMO_CATEGORY("stale_barcode_memo_category"),
    STALE_LAST_CATEGORY("stale_last_category"),
    NEGATIVE_RECORD_BALANCE("negative_record_balance"),
    OPAQUE_IMAGE_URI("opaque_image_uri"),
    NEGATIVE_ITEM_QUANTITY("negative_item_quantity"),
    INCOMPLETE_EXPIRY("incomplete_expiry"),
    FUTURE_CATEGORY_BINDING_ITEM("future_category_binding_item"),
    FUTURE_CATEGORY_BINDING_CATEGORY_RULE("future_category_binding_category_rule"),
    FUTURE_CATEGORY_BINDING_BARCODE_MEMO("future_category_binding_barcode_memo"),
    FUTURE_CATEGORY_BINDING_LAST_MEMO("future_category_binding_last_memo"),
    UNSUPPORTED_LAST_CATEGORY_MEMO("unsupported_last_category_memo"),
    EXHAUSTED_SEQUENCE_CATEGORY("exhausted_sequence_category"),
    EXHAUSTED_SEQUENCE_ITEM("exhausted_sequence_item"),
    EXHAUSTED_SEQUENCE_STOCK_RECORD("exhausted_sequence_stock_record"),
    EXHAUSTED_SEQUENCE_CATEGORY_RULE("exhausted_sequence_category_rule"),
    EXHAUSTED_SEQUENCE_BARCODE_MEMO("exhausted_sequence_barcode_memo"),
    UNSUPPORTED_SEED_VERSION("unsupported_seed_version"),
    UNSUPPORTED_DEFAULT_THRESHOLD("unsupported_default_threshold")
}

/** Quarantine observations only. Empty blockers are NOT authorization or proof of restore safety. */
internal data class RecoveryPreflightReport(
    val blockers: Map<RecoveryPreflightFinding, Int>,
    val warnings: Map<RecoveryPreflightFinding, Int>
)

/**
 * Offline, count-only parity with the v1 Python restore_preflight contract.
 * Strict decoding (including canonical digest and relational validation) must
 * complete before reporting. Invalid documents throw the existing fixed-code
 * validation error; there is no result for a partially decoded document.
 *
 * No Android, Room, file, preference, network or restore access. No document
 * normalization or mutation. The report deliberately has no restore-safe flag.
 */
internal object RecoveryPreflightV1 {
    private val decimalThreshold = Regex(
        """[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?"""
    )

    private fun MutableMap<RecoveryPreflightFinding, Int>.increment(finding: RecoveryPreflightFinding, count: Int = 1) {
        if (count != 0) this[finding] = (this[finding] ?: 0) + count
    }

    private fun orderedCounts(source: Map<RecoveryPreflightFinding, Int>): Map<RecoveryPreflightFinding, Int> =
        Collections.unmodifiableMap(source.entries.sortedBy { it.key.code }
            .associateTo(LinkedHashMap<RecoveryPreflightFinding, Int>()) { it.key to it.value })

    private fun supportedThreshold(value: String): Boolean {
        if (value.length > 64 || !decimalThreshold.matches(value)) return false
        val number = value.toDoubleOrNull() ?: return false
        return number.isFinite() && number >= 0.0
    }

    private fun canonicalPositiveLong(value: String): Long? {
        val number = value.toLongOrNull() ?: return null
        return number.takeIf { it > 0L && it.toString() == value }
    }

    /** The input must not be concurrently mutated, as required by the existing decoder. */
    fun inspect(raw: ByteArray): RecoveryPreflightReport {
        val model = RecoverySnapshotDecoderV1.decode(raw)
        val warnings = mutableMapOf<RecoveryPreflightFinding, Int>()
        val blockers = mutableMapOf<RecoveryPreflightFinding, Int>()
        val categories = model.categories.associateBy { it.id }
        val high = model.sequences.category

        for (row in model.categories) {
            // Decoder has already verified parents and actual bounded graph depth.
            val expectedDepth = row.parentId?.let { categories.getValue(it).depth + 1 } ?: 1
            if (row.depth != expectedDepth) {
                warnings.increment(RecoveryPreflightFinding.CATEGORY_DEPTH_MISMATCH)
            }
        }

        fun categoryReference(ref: Long?, stale: RecoveryPreflightFinding, future: RecoveryPreflightFinding) {
            if (ref == null || ref in categories) return
            warnings.increment(stale)
            if (ref > high) blockers.increment(future)
        }
        model.items.forEach { row ->
            categoryReference(row.categoryId, RecoveryPreflightFinding.STALE_ITEM_CATEGORY,
                RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_ITEM)
            if (row.imageUri != null) warnings.increment(RecoveryPreflightFinding.OPAQUE_IMAGE_URI)
            if (row.quantity < 0.0) warnings.increment(RecoveryPreflightFinding.NEGATIVE_ITEM_QUANTITY)
            if (row.expiryEnabled && (row.productionDate == null || row.shelfLifeDays == null || row.shelfLifeDays <= 0)) {
                warnings.increment(RecoveryPreflightFinding.INCOMPLETE_EXPIRY)
            }
        }
        model.rules.forEach { row ->
            categoryReference(row.categoryId, RecoveryPreflightFinding.STALE_CATEGORY_RULE_CATEGORY,
                RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_CATEGORY_RULE)
        }
        model.barcodes.forEach { row ->
            categoryReference(row.categoryId, RecoveryPreflightFinding.STALE_BARCODE_MEMO_CATEGORY,
                RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_BARCODE_MEMO)
        }
        model.records.forEach { row ->
            if (row.beforeQty < 0.0 || row.afterQty < 0.0) {
                warnings.increment(RecoveryPreflightFinding.NEGATIVE_RECORD_BALANCE)
            }
        }

        val memos = model.memos.associateBy { it.key }
        memos["last_category_id"]?.value?.let { rawLast ->
            // The Python warning compares the original canonical string, not a
            // permissively parsed ID; a noncanonical value is stale AND unsupported.
            val number = canonicalPositiveLong(rawLast)
            if (number == null || number !in categories) {
                warnings.increment(RecoveryPreflightFinding.STALE_LAST_CATEGORY)
            }
            if (number == null) {
                blockers.increment(RecoveryPreflightFinding.UNSUPPORTED_LAST_CATEGORY_MEMO)
            } else if (number !in categories && number > high) {
                blockers.increment(RecoveryPreflightFinding.FUTURE_CATEGORY_BINDING_LAST_MEMO)
            }
        }

        val seq = model.sequences
        listOf(
            seq.category to RecoveryPreflightFinding.EXHAUSTED_SEQUENCE_CATEGORY,
            seq.item to RecoveryPreflightFinding.EXHAUSTED_SEQUENCE_ITEM,
            seq.stockRecord to RecoveryPreflightFinding.EXHAUSTED_SEQUENCE_STOCK_RECORD,
            seq.categoryRule to RecoveryPreflightFinding.EXHAUSTED_SEQUENCE_CATEGORY_RULE,
            seq.barcodeMemo to RecoveryPreflightFinding.EXHAUSTED_SEQUENCE_BARCODE_MEMO
        ).forEach { (value, finding) ->
            if (value == Long.MAX_VALUE) blockers.increment(finding)
        }
        if (memos["seed_version"]?.value != "2") {
            blockers.increment(RecoveryPreflightFinding.UNSUPPORTED_SEED_VERSION)
        }
        memos["default_low_threshold"]?.value?.let { value ->
            if (!supportedThreshold(value)) {
                blockers.increment(RecoveryPreflightFinding.UNSUPPORTED_DEFAULT_THRESHOLD)
            }
        }

        // The existing contract quarantines these warning categories pending
        // actual destination compatibility proof. Counts remain in BOTH maps.
        listOf(
            RecoveryPreflightFinding.CATEGORY_DEPTH_MISMATCH,
            RecoveryPreflightFinding.NEGATIVE_RECORD_BALANCE,
            RecoveryPreflightFinding.NEGATIVE_ITEM_QUANTITY,
            RecoveryPreflightFinding.INCOMPLETE_EXPIRY
        ).forEach { finding -> blockers.increment(finding, warnings[finding] ?: 0) }

        return RecoveryPreflightReport(orderedCounts(blockers), orderedCounts(warnings))
    }
}
