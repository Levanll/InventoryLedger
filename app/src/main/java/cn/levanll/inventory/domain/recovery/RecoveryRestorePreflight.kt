package cn.levanll.inventory.domain.recovery

import java.util.Collections
import java.util.TreeMap

/**
 * Count-only offline compatibility assessment. No application/Room access,
 * no modification of input, and no interpretation of text as SQL or URIs.
 * Not a restore authorization: even zero blockers do not establish that
 * Android storage round-trip, destination migration or replacement is safe.
 */
internal data class RecoveryRestorePreflightReport(
    val blockers: Map<String, Int>,
    val warnings: Map<String, Int>
) {
    val blockedByContract: Boolean get() = blockers.isNotEmpty()
}

internal object RecoveryRestorePreflight {
    private const val MAX_ROWS = 100_000
    private val canonicalLong = Regex("0|-?[1-9][0-9]*")
    private val decimalThreshold = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")

    // Python restore_preflight and validate_payload use raw canonical ID strings.
    // Do not treat a noncanonical memo like "01" or "+1" as category ID 1.
    private fun positiveCanonicalLong(s: String): Long? {
        if (s.length > 20 || !canonicalLong.matches(s)) return null
        return s.toLongOrNull()?.takeIf { it > 0L }
    }

    private fun thresholdOk(s: String): Boolean {
        if (s.length > 64 || !decimalThreshold.matches(s)) return false
        val value = s.toDoubleOrNull() ?: return false
        return value.isFinite() && value >= 0.0
    }

    /**
     * Assess a typed snapshot using exactly the count-only decisions of the
     * Python v1 verifier. Revalidate the typed model first so this method also
     * fails closed for directly constructed invalid snapshots, not just decoded
     * input. Caller must not mutate lists concurrently during this call.
     */
    fun inspect(snapshot: RecoverySnapshotV1): RecoveryRestorePreflightReport {
        val rowCount = listOf(snapshot.categories.size, snapshot.items.size, snapshot.records.size,
            snapshot.rules.size, snapshot.memos.size, snapshot.barcodes.size).sumOf { it.toLong() }
        require(rowCount <= MAX_ROWS) { "rows_limit" }
        val s = snapshot.copy(
            categories = snapshot.categories.toList(), items = snapshot.items.toList(),
            records = snapshot.records.toList(), rules = snapshot.rules.toList(),
            memos = snapshot.memos.toList(), barcodes = snapshot.barcodes.toList()
        )
        // Same relational and field constraints used by the strict decoder.
        // No byte serialization, no database operations.
        s.payload()

        val warnings = TreeMap<String, Int>()
        val blockers = TreeMap<String, Int>()
        fun warn(code: String) { warnings[code] = (warnings[code] ?: 0) + 1 }
        fun block(code: String) { blockers[code] = (blockers[code] ?: 0) + 1 }

        val categories = s.categories.associateBy { it.id }
        val categoryHigh = s.sequences.category
        for (row in s.categories) {
            // Normative warning compares the stored depths, not a recomputed graph depth.
            val expected = if (row.parentId == null) 1
                else categories.getValue(row.parentId).depth + 1
            if (row.depth != expected) warn("category_depth_mismatch")
        }

        fun categoryReference(ref: Long?, warning: String, blocker: String) {
            if (ref != null && ref !in categories) {
                warn(warning)
                // A future autoincrement ID could bind this stale advisory ref
                // to an unrelated new category. Preserve it but quarantine restore.
                if (ref > categoryHigh) block(blocker)
            }
        }
        for (row in s.items) {
            categoryReference(row.categoryId, "stale_item_category", "future_category_binding_item")
            if (row.imageUri != null) warn("opaque_image_uri")
            if (row.quantity < 0.0) warn("negative_item_quantity")
            if (row.expiryEnabled && (row.productionDate == null ||
                    row.shelfLifeDays == null || row.shelfLifeDays <= 0)) warn("incomplete_expiry")
        }
        for (row in s.rules) {
            categoryReference(row.categoryId, "stale_category_rule_category",
                "future_category_binding_category_rule")
        }
        for (row in s.barcodes) {
            categoryReference(row.categoryId, "stale_barcode_memo_category",
                "future_category_binding_barcode_memo")
        }
        for (row in s.records) {
            if (row.beforeQty < 0.0 || row.afterQty < 0.0) warn("negative_record_balance")
        }

        val memos = s.memos.associate { it.key to it.value }
        val last = memos["last_category_id"]
        if (last != null) {
            val lastId = positiveCanonicalLong(last)
            if (lastId == null || lastId !in categories) {
                warn("stale_last_category")
                if (lastId == null) block("unsupported_last_category_memo")
                else if (lastId > categoryHigh) block("future_category_binding_last_memo")
            }
        }
        // Wrong/missing seed state may trigger writes in ensureSeeded after a
        // future restore; the offline assessment neither fixes nor invokes it.
        if (memos["seed_version"] != "2") block("unsupported_seed_version")
        val threshold = memos["default_low_threshold"]
        if (threshold != null && !thresholdOk(threshold)) block("unsupported_default_threshold")

        val sequences = listOf(
            "category" to s.sequences.category, "item" to s.sequences.item,
            "stock_record" to s.sequences.stockRecord, "category_rule" to s.sequences.categoryRule,
            "barcode_memo" to s.sequences.barcodeMemo
        )
        for ((table, high) in sequences) {
            if (high == Long.MAX_VALUE) block("exhausted_sequence_" + table)
        }
        // Each warned row is counted once per applicable code, exactly as in
        // Python v1; one row may contribute to several distinct codes.
        for (code in listOf("category_depth_mismatch", "negative_record_balance",
                "negative_item_quantity", "incomplete_expiry")) {
            warnings[code]?.let { blockers[code] = it }
        }

        return RecoveryRestorePreflightReport(
            Collections.unmodifiableMap(TreeMap(blockers)),
            Collections.unmodifiableMap(TreeMap(warnings))
        )
    }
}
