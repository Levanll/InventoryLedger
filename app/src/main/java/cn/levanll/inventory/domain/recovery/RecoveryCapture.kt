package cn.levanll.inventory.domain.recovery

import android.annotation.SuppressLint
import android.database.Cursor
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import cn.levanll.inventory.data.db.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Read-only logical snapshot of an already-open v4 AppDatabase.
 * No singleton lookup, DB open/migration on behalf of caller, file or app UI.
 * Call outside any other Room transaction. No result until full encoding succeeds.
 */
internal class RecoveryCapture(private val db: AppDatabase) {
    suspend fun capture(
        appVersion: String,
        requestedAt: Long = System.currentTimeMillis(),
        beforeFirstRead: () -> Unit = {}
    ): ByteArray {
        check(db.isOpen) { "recovery_db_not_open" }
        currentCoroutineContext().ensureActive()
        rejectNestedTransaction()
        val model = db.withTransaction {
            // A caller-owned save rechecks its exact transient URI grant here,
            // after any Room queue wait and before the first logical read.
            // The existing local contract review uses the default no-op.
            currentCoroutineContext().ensureActive()
            beforeFirstRead()
            currentCoroutineContext().ensureActive()
            // No suspend/dispatcher switch while using the direct SupportSQLiteDatabase.
            // Room owns this transaction and its connection/thread.
            val sql = db.openHelper.readableDatabase
            check(sql.inTransaction()) { "recovery_transaction_required" }
            verifyPragmas(sql)
            val counts = preflight(sql)
            val seq = sequence(sql, counts)
            val captured = RecoverySnapshotV1(
                createdAt = requestedAt,
                appVersion = appVersion,
                sequences = seq,
                categories = rows(sql, CATEGORY, counts.getValue(CATEGORY.name), ::readCategory),
                items = rows(sql, ITEM, counts.getValue(ITEM.name), ::readItem),
                records = rows(sql, STOCK_RECORD, counts.getValue(STOCK_RECORD.name), ::readStockRecord),
                rules = rows(sql, CATEGORY_RULE, counts.getValue(CATEGORY_RULE.name), ::readCategoryRule),
                memos = rows(sql, FORM_MEMO, counts.getValue(FORM_MEMO.name), ::readFormMemo),
                barcodes = rows(sql, BARCODE_MEMO, counts.getValue(BARCODE_MEMO.name), ::readBarcodeMemo)
            )
            currentCoroutineContext().ensureActive()
            captured
        }
        // Encode outside read transaction from complete owned values. Bounded encoder
        // rejects overflow/invalid structure; never returns a partial byte array.
        currentCoroutineContext().ensureActive()
        val bytes = withContext(Dispatchers.Default) {
            currentCoroutineContext().ensureActive()
            val encoded = model.encode()
            currentCoroutineContext().ensureActive()
            encoded
        }
        currentCoroutineContext().ensureActive()
        return bytes
    }

    /**
     * Room 2.6.1 (pinned in app/build.gradle.kts): withTransaction propagates
     * suspendingTransactionId via a thread-local context element across dispatchers.
     * This restricted Room assertion is used deliberately alongside the ordinary
     * current-thread check. Re-review it on any Room dependency upgrade.
     */
    @SuppressLint("RestrictedApi")
    private fun rejectNestedTransaction() {
        check(!db.inTransaction()) { "recovery_nested_transaction" }
        try {
            db.assertNotSuspendingTransaction()
        } catch (_: IllegalStateException) {
            throw IllegalStateException("recovery_nested_transaction")
        }
    }

    private data class Spec(val name: String, val columns: List<String>, val text: Set<String>, val key: String)
    private val CATEGORY = Spec("category", listOf("id", "name", "parent_id", "depth", "source", "icon", "sort", "created_at"),
        setOf("name", "source", "icon"), "id")
    private val ITEM = Spec("item", listOf("id", "name", "spec", "unit", "barcode", "category_id", "quantity", "low_threshold", "image_uri", "note", "expiry_enabled", "production_date", "shelf_life_days", "created_at", "updated_at", "deleted_at"),
        setOf("name", "spec", "unit", "barcode", "image_uri", "note"), "id")
    private val STOCK_RECORD = Spec("stock_record", listOf("id", "item_id", "type", "delta", "before_qty", "after_qty", "batch_id", "reason", "note", "reverted_by", "created_at"),
        setOf("type", "batch_id", "reason", "note"), "id")
    private val CATEGORY_RULE = Spec("category_rule", listOf("id", "token", "category_id", "weight", "source", "hit_count", "updated_at"),
        setOf("token", "source"), "id")
    private val FORM_MEMO = Spec("form_memo", listOf("key", "value", "updated_at"),
        setOf("key", "value"), "key")
    private val BARCODE_MEMO = Spec("barcode_memo", listOf("id", "barcode", "name", "brand", "spec", "category_id", "hit_count", "source", "updated_at"),
        setOf("barcode", "name", "brand", "spec", "source"), "id")
    private val specs = listOf(CATEGORY, ITEM, STOCK_RECORD, CATEGORY_RULE, FORM_MEMO, BARCODE_MEMO)
    private val autoNames = setOf("category", "item", "stock_record", "category_rule", "barcode_memo")

    // Identifiers are exclusively hardcoded in private Specs above, never input.
    private fun quote(id: String) = "\"$id\""

    private fun verifyPragmas(sql: SupportSQLiteDatabase) {
        sql.query("PRAGMA user_version").use {
            check(it.moveToFirst() && it.readLong(0) == 4L && !it.moveToNext()) { "recovery_schema" }
        }
        sql.query("PRAGMA encoding").use {
            check(it.moveToFirst() && it.getString(0) == "UTF-8" && !it.moveToNext()) { "recovery_encoding" }
        }
        for (spec in specs) {
            val columns = HashSet<String>()
            sql.query("PRAGMA table_info(${quote(spec.name)})").use { cursor ->
                val index = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) check(columns.add(cursor.getString(index))) { "recovery_schema" }
            }
            check(columns == spec.columns.toSet()) { "recovery_schema" }
        }
    }

    private fun preflight(sql: SupportSQLiteDatabase): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        var totalRows = 0L
        var lowerBound = 0L
        // Check counts before expensive text-size aggregation or row materialization.
        for (spec in specs) {
            val count = sql.query("SELECT COUNT(*) FROM ${quote(spec.name)}").use { cursor ->
                check(cursor.moveToFirst()) { "recovery_count" }
                cursor.readLong(0)
            }
            check(count in 0L..100_000L && totalRows + count <= 100_000L) { "recovery_rows_limit" }
            totalRows += count
            counts[spec.name] = count.toInt()
            // Lower bound for row JSON: braces, commas, quoted ASCII keys, colon,
            // at least one byte per value. Avoid allocating >8MiB minimum payload.
            val minRowBytes = 2L + (spec.columns.size - 1) +
                spec.columns.sumOf { it.length.toLong() + 4 }
            lowerBound += minRowBytes * count
            check(lowerBound <= RecoveryWire.MAX_BYTES) { "recovery_byte_limit" }
        }
        var totalTextBytes = 0L
        for (spec in specs) {
            val textColumns = spec.columns.filter { it in spec.text }.map(::quote)
            check(textColumns.isNotEmpty()) { "recovery_schema" }
            val lengths = textColumns.map { "coalesce(length(CAST($it AS BLOB)),0)" }
            val rowSum = lengths.joinToString(" + ")
            val rowMax = if (lengths.size == 1) lengths.single() else "max(${lengths.joinToString(",")})"
            val badType = textColumns.joinToString(" OR ") { "($it IS NOT NULL AND typeof($it) <> 'text')" }
            val query = "SELECT coalesce(sum($rowSum),0),coalesce(max($rowMax),0)," +
                "coalesce(sum(CASE WHEN $badType THEN 1 ELSE 0 END),0) FROM ${quote(spec.name)}"
            sql.query(query).use { cursor ->
                check(cursor.moveToFirst()) { "recovery_count" }
                val bytes = cursor.readLong(0)
                val max = cursor.readLong(1)
                val bad = cursor.readLong(2)
                check(bad == 0L) { "recovery_text_type" }
                check(max in 0L..RecoveryWire.MAX_TEXT_BYTES.toLong()) { "recovery_text_limit" }
                check(bytes >= 0 && bytes <= RecoveryWire.MAX_BYTES - totalTextBytes) { "recovery_byte_limit" }
                totalTextBytes += bytes
                // Raw UTF-8 text cannot serialize smaller than itself. The previous
                // lower bound counted one minimum byte per value, which can overlap
                // text byte counts, so do not add both and falsely reject valid data.
            }
        }
        return counts
    }

    private fun sequence(sql: SupportSQLiteDatabase, counts: Map<String, Int>): RecoverySequences {
        val values = HashMap<String, Long>()
        // Restrict lookup to the five application AUTOINCREMENT tables.
        sql.query("SELECT name,seq FROM sqlite_sequence WHERE name IN " +
            "('category','item','stock_record','category_rule','barcode_memo')").use { cursor ->
            while (cursor.moveToNext()) {
                check(cursor.getType(0) == Cursor.FIELD_TYPE_STRING) { "recovery_sequence" }
                val name = cursor.getString(0)
                val seq = cursor.readLong(1)
                check(name in autoNames && seq >= 0L && values.put(name, seq) == null) { "recovery_sequence" }
            }
        }
        fun high(name: String): Long = values[name] ?: run {
            check(counts.getValue(name) == 0) { "recovery_sequence_missing" }
            0L
        }
        return RecoverySequences(high("category"), high("item"), high("stock_record"),
            high("category_rule"), high("barcode_memo"))
    }

    private fun <T> rows(sql: SupportSQLiteDatabase, spec: Spec, expected: Int, read: (Cursor) -> T): List<T> {
        val projection = spec.columns.joinToString(",") {
            val q = quote(it)
            if (it in spec.text) "CAST($q AS BLOB)" else q
        }
        val result = ArrayList<T>(expected)
        sql.query("SELECT $projection FROM ${quote(spec.name)} ORDER BY ${quote(spec.key)}").use { cursor ->
            while (cursor.moveToNext()) {
                check(result.size < expected) { "recovery_count_mismatch" }
                result.add(read(cursor))
            }
        }
        check(result.size == expected) { "recovery_count_mismatch" }
        return result
    }

    private fun Cursor.readLong(index: Int): Long {
        check(getType(index) == Cursor.FIELD_TYPE_INTEGER) { "recovery_integer" }
        return getLong(index)
    }

    private fun Cursor.readInt(index: Int): Int {
        val n = readLong(index)
        check(n in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { "recovery_int_range" }
        return n.toInt()
    }

    private fun Cursor.readReal(index: Int): Double {
        // REAL-affinity columns should be FLOAT on read; don't coerce a malformed
        // TEXT/BLOB/INTEGER storage result or silently lose integer precision.
        check(getType(index) == Cursor.FIELD_TYPE_FLOAT) { "recovery_real" }
        val d = getDouble(index)
        check(d.isFinite()) { "recovery_real_finite" }
        return d
    }

    private fun Cursor.readBool(index: Int): Boolean {
        val n = readLong(index)
        check(n == 0L || n == 1L) { "recovery_bool" }
        return n == 1L
    }

    private fun Cursor.readText(index: Int): String {
        // Storage class and byte length were checked in the same transaction.
        // Decode raw UTF-8 BLOB with REPORT; no replacement/truncation of invalid bytes.
        check(getType(index) == Cursor.FIELD_TYPE_BLOB) { "recovery_text_type" }
        val bytes = getBlob(index)
        check(bytes.size <= RecoveryWire.MAX_TEXT_BYTES) { "recovery_text_limit" }
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw IllegalStateException("recovery_utf8")
        }
    }

    private fun readCategory(row: Cursor) = RecoveryCategoryRow(
        id = row.readLong(0),
        name = row.readText(1),
        parentId = if (row.isNull(2)) null else row.readLong(2),
        depth = row.readInt(3),
        source = row.readText(4),
        icon = if (row.isNull(5)) null else row.readText(5),
        sort = row.readInt(6),
        createdAt = row.readLong(7)
    )

    private fun readItem(row: Cursor) = RecoveryItemRow(
        id = row.readLong(0),
        name = row.readText(1),
        spec = row.readText(2),
        unit = row.readText(3),
        barcode = if (row.isNull(4)) null else row.readText(4),
        categoryId = if (row.isNull(5)) null else row.readLong(5),
        quantity = row.readReal(6),
        lowThreshold = row.readReal(7),
        imageUri = if (row.isNull(8)) null else row.readText(8),
        note = if (row.isNull(9)) null else row.readText(9),
        expiryEnabled = row.readBool(10),
        productionDate = if (row.isNull(11)) null else row.readLong(11),
        shelfLifeDays = if (row.isNull(12)) null else row.readInt(12),
        createdAt = row.readLong(13),
        updatedAt = row.readLong(14),
        deletedAt = if (row.isNull(15)) null else row.readLong(15)
    )

    private fun readStockRecord(row: Cursor) = RecoveryStockRecordRow(
        id = row.readLong(0),
        itemId = row.readLong(1),
        type = row.readText(2),
        delta = row.readReal(3),
        beforeQty = row.readReal(4),
        afterQty = row.readReal(5),
        batchId = if (row.isNull(6)) null else row.readText(6),
        reason = if (row.isNull(7)) null else row.readText(7),
        note = if (row.isNull(8)) null else row.readText(8),
        revertedBy = if (row.isNull(9)) null else row.readLong(9),
        createdAt = row.readLong(10)
    )

    private fun readCategoryRule(row: Cursor) = RecoveryCategoryRuleRow(
        id = row.readLong(0),
        token = row.readText(1),
        categoryId = row.readLong(2),
        weight = row.readReal(3),
        source = row.readText(4),
        hitCount = row.readInt(5),
        updatedAt = row.readLong(6)
    )

    private fun readFormMemo(row: Cursor) = RecoveryFormMemoRow(
        key = row.readText(0),
        value = row.readText(1),
        updatedAt = row.readLong(2)
    )

    private fun readBarcodeMemo(row: Cursor) = RecoveryBarcodeMemoRow(
        id = row.readLong(0),
        barcode = row.readText(1),
        name = row.readText(2),
        brand = if (row.isNull(3)) null else row.readText(3),
        spec = if (row.isNull(4)) null else row.readText(4),
        categoryId = if (row.isNull(5)) null else row.readLong(5),
        hitCount = row.readInt(6),
        source = row.readText(7),
        updatedAt = row.readLong(8)
    )
}
