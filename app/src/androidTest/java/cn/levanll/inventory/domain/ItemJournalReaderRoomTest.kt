package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** Disposable in-memory Room only. No real app database, stock operations or raw data output. */
class ItemJournalReaderRoomTest {
    private val at = 1764979200000L
    private val earlier = 1761868800000L

    private fun gate(ok: Boolean, stage: String) {
        if (!ok) throw AssertionError("QA_ITEM_JOURNAL_" + stage)
    }

    private fun newDb(): AppDatabase {
        val inst = InstrumentationRegistry.getInstrumentation()
        gate(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            inst.targetContext.packageName == "cn.levanll.inventory.next" &&
            (inst.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0, "DISPOSABLE_IDENTITY")
        return Room.inMemoryDatabaseBuilder(inst.targetContext, AppDatabase::class.java).build()
    }

    private suspend fun withDb(block: suspend (AppDatabase) -> Unit) {
        val db = newDb()
        try {
            db.openHelper.writableDatabase
            block(db)
        } finally { db.close() }
    }

    private suspend fun item(db: AppDatabase, qty: Double = 4.0, deleted: Boolean = false): Long =
        db.itemDao().insert(ItemEntity(name = "QA Same", spec = "QA Spec", unit = "件",
            barcode = "QA-SAME-CODE", quantity = qty, createdAt = earlier, updatedAt = at,
            deletedAt = if (deleted) at else null))

    private suspend fun record(db: AppDatabase, itemId: Long, whenMs: Long = at, kind: String = "IN",
        reason: String? = null, delta: Double = 1.0, before: Double = 3.0, after: Double = 4.0,
        note: String? = null, batch: String? = null): Long =
        db.recordDao().insert(StockRecordEntity(itemId = itemId, type = kind, delta = delta,
            beforeQty = before, afterQty = after, reason = reason, note = note, batchId = batch, createdAt = whenMs))

    private fun ready(result: ItemJournalObservation): ItemJournalObservation.Ready {
        gate(result is ItemJournalObservation.Ready, "EXPECTED_READY")
        return result as ItemJournalObservation.Ready
    }

    private suspend fun canonical(db: AppDatabase): ByteArray =
        RecoveryCapture(db).capture("synthetic-journal", at)

    private fun verifyCanonical(before: ByteArray, after: ByteArray) =
        gate(before.contentEquals(after), "CANONICAL_SIX_TABLES_SEQUENCE_CHANGED")

    @Test fun actualIdentityAndZeroFiftyFiftyOneBoundariesRemainReadOnly() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                val items = db.withTransaction {
                    listOf(item(db, 0.0), item(db), item(db), item(db), item(db), item(db, deleted = true))
                }
                val zero = items[0]; val fifty = items[1]; val fiftyOne = items[2]
                val extra = items[3]; val other = items[4]; val deleted = items[5]
                suspend fun rows(id: Long, count: Int): List<Long> = db.withTransaction {
                    (1..count).map { index -> record(db, id, if (index <= 25) earlier else at) }
                }
                val fiftyIds = rows(fifty, 50)
                val fiftyOneIds = rows(fiftyOne, 51)
                val extraIds = rows(extra, 53)
                val otherId = record(db, other, at + 1)
                record(db, deleted, at + 2)
                // Same exact entry retained, current unit changed after historical records.
                db.withTransaction {
                    val current = requireNotNull(db.itemDao().getById(fiftyOne))
                    db.itemDao().update(current.copy(unit = "g", quantity = 7.25, updatedAt = at + 3))
                }
                val snapshot = canonical(db)
                val reader = ItemJournalReader(db)
                val empty = ready(reader.observe(zero))
                gate(empty.currentItem.id == zero && empty.window.rows.isEmpty() &&
                    !empty.window.hasOlderMatchingRecordObserved &&
                    empty.currentItem.quantity == JournalNumber.Real(0.0.toRawBits()), "EMPTY_RETAINED_ZERO")
                suspend fun prefix(id: Long, ids: List<Long>, hasOlder: Boolean) {
                    val result = ready(reader.observe(id))
                    gate(result.currentItem.id == id && result.window.rows.map { it.id } == ids.asReversed().take(50) &&
                        result.window.rows.all { it.itemId == id } &&
                        result.window.hasOlderMatchingRecordObserved == hasOlder &&
                        result.window.rows.none { it.id == otherId }, "EXACT_PREFIX_AND_LOOKAHEAD")
                }
                prefix(fifty, fiftyIds, false)
                prefix(fiftyOne, fiftyOneIds, true)
                prefix(extra, extraIds, true)
                val changed = ready(reader.observe(fiftyOne))
                gate(changed.currentItem.unit == "g" && changed.currentItem.quantity == JournalNumber.Real(7.25.toRawBits()) &&
                    changed.currentItem.name == "QA Same" && changed.currentItem.spec == "QA Spec" &&
                    changed.window.rows.first().after == JournalNumber.Real(4.0.toRawBits()), "CURRENT_IDENTITY_SEPARATE")
                gate(ready(reader.observe(other)).window.rows.map { it.id } == listOf(otherId), "SAME_LABEL_DIFFERENT_ID")
                gate(reader.observe(deleted) === ItemJournalObservation.DeletedItem, "DELETED_NOT_EMPTY")
                gate(reader.observe(Long.MAX_VALUE) === ItemJournalObservation.MissingItem, "MISSING_NOT_EMPTY")
                gate(reader.observe(0) === ItemJournalObservation.InvalidTarget &&
                    reader.observe(-1) === ItemJournalObservation.InvalidTarget, "INVALID_TARGET")
                verifyCanonical(snapshot, canonical(db))
            }
        }
    }

    /** Independent typed observation of one seeded numeric column, without arithmetic. */
    private fun observedNumber(c: Cursor, typeIndex: Int, valueIndex: Int): JournalNumber {
        gate(c.getType(typeIndex) == Cursor.FIELD_TYPE_STRING, "ORACLE_TYPE_TAG")
        return when (c.getString(typeIndex)) {
            "integer" -> {
                gate(c.getType(valueIndex) == Cursor.FIELD_TYPE_INTEGER, "ORACLE_INTEGER_TYPE")
                JournalNumber.Integer(c.getLong(valueIndex))
            }
            "real" -> {
                gate(c.getType(valueIndex) == Cursor.FIELD_TYPE_FLOAT, "ORACLE_REAL_TYPE")
                val d = c.getDouble(valueIndex)
                gate(d.isFinite(), "ORACLE_FINITE")
                JournalNumber.Real(d.toRawBits())
            }
            else -> throw AssertionError("QA_ITEM_JOURNAL_ORACLE_NUMERIC_TYPE")
        }
    }

    @Test fun actualObservedNumbersIndependentKindReasonAndReferenceRemainReadOnly() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                val target = item(db)
                val anotherItem = item(db)
                val otherRecord = record(db, anotherItem, at + 20)
                val a = record(db, target, kind = "IN", reason = "MANUAL", delta = -1.125, before = -3.5, after = 0.125)
                val b = record(db, target, kind = "ADJUST", reason = "COUNT", delta = 0.0, before = -0.0, after = 0.0)
                val c = record(db, target, kind = "OUT", reason = "REVERT", delta = -Double.MAX_VALUE,
                    before = Double.MAX_VALUE, after = Double.MIN_VALUE)
                val d = record(db, target, kind = "QA_FUTURE", reason = "QA_UNKNOWN_REASON",
                    note = "N".repeat(8192), batch = "B".repeat(8192))
                val e = record(db, target, kind = "IN", reason = null)
                val f = record(db, target, kind = "OUT", reason = "")
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.execSQL("UPDATE stock_record SET reverted_by=? WHERE id=?", arrayOf(a, a))
                    sql.execSQL("UPDATE stock_record SET reverted_by=? WHERE id=?", arrayOf(otherRecord, b))
                    sql.execSQL("UPDATE stock_record SET reverted_by=? WHERE id=?", arrayOf(Long.MAX_VALUE, c))
                    // Invalid raw bytes in an intentionally unselected field, not a record-token defect.
                    sql.execSQL("UPDATE stock_record SET note=CAST(X'80' AS TEXT) WHERE id=?", arrayOf(e))
                }
                val oracle = db.withTransaction {
                    val sql = db.openHelper.readableDatabase
                    listOf(a, b, c, d, e, f).associateWith { id ->
                        sql.query("SELECT typeof(delta),delta,typeof(before_qty),before_qty,typeof(after_qty),after_qty FROM stock_record WHERE id=?",
                            arrayOf(id)).use { cursor ->
                            gate(cursor.moveToFirst(), "ORACLE_ROW")
                            val values = listOf(observedNumber(cursor, 0, 1), observedNumber(cursor, 2, 3), observedNumber(cursor, 4, 5))
                            gate(!cursor.moveToNext(), "ORACLE_SINGLE_ROW")
                            values
                        }
                    }
                }
                gate(oracle.getValue(a) == listOf(JournalNumber.Real((-1.125).toRawBits()),
                    JournalNumber.Real((-3.5).toRawBits()), JournalNumber.Real(0.125.toRawBits())), "ORACLE_NONINFERRED_VALUES")
                gate(oracle.getValue(c) == listOf(JournalNumber.Real((-Double.MAX_VALUE).toRawBits()),
                    JournalNumber.Real(Double.MAX_VALUE.toRawBits()), JournalNumber.Real(Double.MIN_VALUE.toRawBits())), "ORACLE_FINITE_EXTREMES")
                val before = rawWitness(db)
                val rows = ready(ItemJournalReader(db).observe(target)).window.rows
                gate(rows.map { it.id } == listOf(f, e, d, c, b, a) && rows.none { it.id == otherRecord }, "RAW_EXACT_ORDER")
                for (row in rows) gate(listOf(row.delta, row.before, row.after) == oracle.getValue(row.id), "RAW_OBSERVED_NUMERIC")
                val byId = rows.associateBy { it.id }
                fun label(id: Long, kind: JournalKind, reason: JournalReason, ref: Long? = null) {
                    val row = byId.getValue(id)
                    gate(row.kind == kind && row.reason == reason && row.recordedReversalReferenceId == ref, "INDEPENDENT_KIND_REASON_REFERENCE")
                }
                label(a, JournalKind.IN, JournalReason.MANUAL, a)
                label(b, JournalKind.ADJUST, JournalReason.COUNT, otherRecord)
                label(c, JournalKind.OUT, JournalReason.REVERT, Long.MAX_VALUE)
                label(d, JournalKind.UNKNOWN, JournalReason.UNKNOWN)
                label(e, JournalKind.IN, JournalReason.NONE)
                label(f, JournalKind.OUT, JournalReason.UNKNOWN)
                verifyRaw(before, rawWitness(db))
            }
        }
    }

    private data class CorruptCase(val statement: String, val table: String, val column: String,
                                   val expectedType: String, val byteLength: Long? = null, val expectedHex: String? = null)

    @Test fun actualMalformedSelectedAndLookaheadFailClosedWithoutRawMutation() = runBlocking(Dispatchers.IO) {
        withTimeout(120_000) {
            val cases = listOf(
                CorruptCase("UPDATE stock_record SET delta='QA_invalid' WHERE id=?", "stock_record", "delta", "text", 10L),
                CorruptCase("UPDATE stock_record SET before_qty=X'01' WHERE id=?", "stock_record", "before_qty", "blob", 1L),
                CorruptCase("UPDATE stock_record SET after_qty=1e999 WHERE id=?", "stock_record", "after_qty", "real"),
                CorruptCase("UPDATE stock_record SET type=X'49' WHERE id=?", "stock_record", "type", "blob", 1L),
                CorruptCase("UPDATE stock_record SET reason=CAST(X'80' AS TEXT) WHERE id=?", "stock_record", "reason", "text", 1L, "80"),
                CorruptCase("UPDATE stock_record SET reason=printf('%065d',0) WHERE id=?", "stock_record", "reason", "text", 65L),
                CorruptCase("UPDATE stock_record SET type=printf('%033d',0) WHERE id=?", "stock_record", "type", "text", 33L),
                CorruptCase("UPDATE stock_record SET created_at='QA_invalid' WHERE id=?", "stock_record", "created_at", "text", 10L),
                CorruptCase("UPDATE stock_record SET reverted_by='QA_invalid' WHERE id=?", "stock_record", "reverted_by", "text", 10L),
                CorruptCase("UPDATE stock_record SET reverted_by=0 WHERE id=?", "stock_record", "reverted_by", "integer"),
                CorruptCase("UPDATE item SET name=CAST(X'80' AS TEXT) WHERE id=?", "item", "name", "text", 1L, "80"),
                CorruptCase("UPDATE item SET unit=printf('%0129d',0) WHERE id=?", "item", "unit", "text", 129L),
                CorruptCase("UPDATE item SET name='' WHERE id=?", "item", "name", "text", 0L),
                CorruptCase("UPDATE item SET quantity=X'01' WHERE id=?", "item", "quantity", "blob", 1L),
                CorruptCase("UPDATE item SET deleted_at='QA_invalid' WHERE id=?", "item", "deleted_at", "text", 10L)
            )
            for (case in cases) withDb { db ->
                val target = item(db)
                val id = record(db, target)
                val selected = if (case.table == "item") target else id
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.execSQL(case.statement, arrayOf(selected))
                    // Table/column identifiers come only from fixed cases above.
                    val col = quote(case.column)
                    sql.query("SELECT typeof($col), length(CAST($col AS BLOB)), CASE WHEN typeof($col) IN ('integer','real') THEN $col END, CASE WHEN typeof($col) IN ('text','blob') THEN hex(CAST($col AS BLOB)) END FROM ${quote(case.table)} WHERE id=?",
                        arrayOf(selected)).use { cur ->
                        gate(cur.moveToFirst() && cur.getType(0) == Cursor.FIELD_TYPE_STRING &&
                            cur.getString(0) == case.expectedType, "MALFORMED_SEED_ACTUAL_TYPE")
                        case.byteLength?.let { gate(cur.getType(1) == Cursor.FIELD_TYPE_INTEGER && cur.getLong(1) == it, "MALFORMED_SEED_ACTUAL_LENGTH") }
                        case.expectedHex?.let { gate(cur.getType(3) == Cursor.FIELD_TYPE_STRING && cur.getString(3) == it, "MALFORMED_SEED_ACTUAL_BYTES") }
                        if (case.expectedType == "real") gate(cur.getType(2) == Cursor.FIELD_TYPE_FLOAT &&
                            cur.getDouble(2).isInfinite(), "MALFORMED_SEED_INFINITY_REAL")
                        if (case.column == "reverted_by" && case.expectedType == "integer")
                            gate(cur.getType(2) == Cursor.FIELD_TYPE_INTEGER && cur.getLong(2) == 0L, "MALFORMED_SEED_ZERO_REFERENCE")
                        gate(!cur.moveToNext(), "MALFORMED_SEED_SINGLE_ROW")
                    }
                }
                val before = rawWitness(db)
                gate(ItemJournalReader(db).observe(target) === ItemJournalObservation.Unsupported, "MALFORMED_NOT_EMPTY_OR_PARTIAL")
                verifyRaw(before, rawWitness(db))
            }
            for (count in listOf(51, 52)) withDb { db ->
                val target = item(db)
                val ids = db.withTransaction { (1..count).map { record(db, target, at + it) } }
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.execSQL("UPDATE stock_record SET reason=CAST(X'80' AS TEXT) WHERE id=?", arrayOf(ids.first()))
                    sql.query("SELECT id,typeof(reason),hex(CAST(reason AS BLOB)) FROM stock_record WHERE item_id=? ORDER BY created_at DESC,id DESC LIMIT 1 OFFSET ?",
                        arrayOf(target, count - 1)).use { cur ->
                        gate(cur.moveToFirst() && cur.getLong(0) == ids.first() && cur.getString(1) == "text" &&
                            cur.getString(2) == "80" && !cur.moveToNext(), "MALFORMED_LOOKAHEAD_POSITION")
                    }
                }
                val before = rawWitness(db)
                val result = ItemJournalReader(db).observe(target)
                if (count == 51) gate(result === ItemJournalObservation.Unsupported, "MALFORMED_51ST_FAIL_CLOSED")
                else {
                    val w = ready(result).window
                    gate(w.rows.map { it.id } == ids.asReversed().take(50) && w.hasOlderMatchingRecordObserved,
                        "OUTSIDE_51_NOT_VALIDATED")
                }
                verifyRaw(before, rawWitness(db))
            }
        }
    }

    @Test fun actualNestedReadFailureAndQueuedCancellationNeverReturnPartial() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            val unopened = newDb()
            try {
                gate(!unopened.isOpen && ItemJournalReader(unopened).observe(1) === ItemJournalObservation.ReadFailed,
                    "UNOPENED_READ_FAILED")
            } finally { unopened.close() }
            withDb { db ->
                val target = item(db)
                val row = record(db, target)
                val reader = ItemJournalReader(db)
                val before = canonical(db)
                db.withTransaction {
                    gate(reader.observe(target) === ItemJournalObservation.ReadFailed, "NESTED_REFUSED")
                    gate(withContext(Dispatchers.Default) { reader.observe(target) } === ItemJournalObservation.ReadFailed,
                        "INHERITED_NESTED_REFUSED")
                }
                coroutineScope {
                    val held = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    val holder = async {
                        db.withTransaction {
                            held.complete(Unit)
                            release.await()
                        }
                    }
                    held.await()
                    val live = async(start = CoroutineStart.UNDISPATCHED) { reader.observe(target) }
                    val cancelled = async(start = CoroutineStart.UNDISPATCHED) { reader.observe(target) }
                    try {
                        gate(!live.isCompleted && !cancelled.isCompleted, "HELD_TRANSACTION_BLOCKS_BOTH")
                        cancelled.cancel()
                    } finally { release.complete(Unit) }
                    holder.await()
                    try {
                        cancelled.await()
                        throw AssertionError("QA_ITEM_JOURNAL_CANCEL_RETURNED")
                    } catch (_: CancellationException) {
                        gate(cancelled.isCancelled, "CANCELLATION_PROPAGATED")
                    }
                    gate(ready(live.await()).window.rows.map { it.id } == listOf(row), "LIVE_AFTER_HELD_TRANSACTION")
                }
                verifyCanonical(before, canonical(db))
            }
            val closed = newDb()
            closed.openHelper.writableDatabase
            closed.close()
            gate(ItemJournalReader(closed).observe(1) === ItemJournalObservation.ReadFailed, "CLOSED_READ_FAILED")
            // No after-witness is possible for inaccessible closed/unopened databases.
        }
    }

    // QA-only bounded observable typed witness. Never a recovery reader or export.
    private data class TableSpec(val name: String, val columns: List<String>, val cap: Int = 1000)
    private val tables = listOf(
        TableSpec("category", listOf("id","name","parent_id","depth","source","icon","sort","created_at")),
        TableSpec("item", listOf("id","name","spec","unit","barcode","category_id","quantity","low_threshold","image_uri","note",
            "expiry_enabled","production_date","shelf_life_days","created_at","updated_at","deleted_at")),
        TableSpec("stock_record", listOf("id","item_id","type","delta","before_qty","after_qty","batch_id","reason","note","reverted_by","created_at")),
        TableSpec("category_rule", listOf("id","token","category_id","weight","source","hit_count","updated_at")),
        TableSpec("form_memo", listOf("key","value","updated_at")),
        TableSpec("barcode_memo", listOf("id","barcode","name","brand","spec","category_id","hit_count","source","updated_at")),
        TableSpec("sqlite_sequence", listOf("name","seq"), 32)
    )
    private val cellCap = 65_536L
    private val aggregateCap = 16L * 1024 * 1024
    private fun quote(identifier: String): String = "\"$identifier\""
    private data class TableWitness(val spec: TableSpec, val rows: List<ByteArray>)

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (index in 0 until minOf(a.size, b.size)) {
            val compared = (a[index].toInt() and 255).compareTo(b[index].toInt() and 255)
            if (compared != 0) return compared
        }
        return a.size.compareTo(b.size)
    }

    private suspend fun rawWitness(db: AppDatabase): List<TableWitness> = db.withTransaction {
        val sql = db.openHelper.readableDatabase
        gate(sql.inTransaction(), "RAW_TRANSACTION")
        sql.query("PRAGMA encoding").use { cur ->
            gate(cur.moveToFirst() && cur.getString(0) == "UTF-8" && !cur.moveToNext(), "RAW_UTF8")
        }
        var remaining = aggregateCap
        fun reserve(bytes: Long) {
            gate(bytes >= 0 && bytes <= remaining, "RAW_AGGREGATE_BOUND")
            remaining -= bytes
        }
        tables.map { spec ->
            val names = mutableListOf<String>()
            sql.query("PRAGMA table_info(${quote(spec.name)})").use { cur ->
                while (cur.moveToNext()) {
                    gate(names.size < spec.columns.size, "RAW_SCHEMA_COLUMN_BOUND")
                    names += cur.getString(1)
                }
            }
            gate(names.size == spec.columns.size && names.toSet() == spec.columns.toSet(), "RAW_SCHEMA_COLUMNS")
            reserve(8L + spec.name.length + spec.columns.sumOf { 4L + it.length })
            val projection = spec.columns.joinToString(", ") { name ->
                val column = quote(name)
                "typeof($column), CASE WHEN typeof($column) IN ('text','blob') THEN length(CAST($column AS BLOB)) END, " +
                    "CASE WHEN typeof($column)='text' AND length(CAST($column AS BLOB)) <= $cellCap THEN CAST($column AS BLOB) " +
                    "WHEN typeof($column)='blob' AND length($column) <= $cellCap THEN $column " +
                    "WHEN typeof($column) IN ('integer','real') THEN $column END"
            }
            val rows = sql.query("SELECT $projection FROM ${quote(spec.name)} LIMIT ?", arrayOf(spec.cap + 1)).use { cur ->
                val count = cur.count
                gate(count in 0..spec.cap && cur.columnCount == spec.columns.size * 3, "RAW_CURSOR_BOUND")
                val rows = ArrayList<ByteArray>(count)
                while (cur.moveToNext()) {
                    gate(rows.size < count, "RAW_CURSOR_COUNT")
                    reserve(4) // row length envelope in overall bound
                    val bytes = ByteArrayOutputStream()
                    DataOutputStream(bytes).use { out ->
                        for (i in spec.columns.indices) {
                            val tag = i * 3
                            val length = tag + 1
                            val value = tag + 2
                            gate(cur.getType(tag) == Cursor.FIELD_TYPE_STRING, "RAW_TYPE_TAG")
                            when (cur.getString(tag)) {
                                "null" -> {
                                    gate(cur.isNull(length) && cur.isNull(value), "RAW_NULL")
                                    reserve(1); out.writeByte(0)
                                }
                                "integer" -> {
                                    gate(cur.isNull(length) && cur.getType(value) == Cursor.FIELD_TYPE_INTEGER, "RAW_INTEGER")
                                    reserve(9); out.writeByte(1); out.writeLong(cur.getLong(value))
                                }
                                "real" -> {
                                    gate(cur.isNull(length) && cur.getType(value) == Cursor.FIELD_TYPE_FLOAT, "RAW_REAL")
                                    reserve(9); out.writeByte(2); out.writeLong(cur.getDouble(value).toRawBits())
                                }
                                "text", "blob" -> {
                                    gate(cur.getType(length) == Cursor.FIELD_TYPE_INTEGER &&
                                        cur.getType(value) == Cursor.FIELD_TYPE_BLOB, "RAW_BOUNDED_BYTES")
                                    val n = cur.getLong(length)
                                    gate(n in 0L..cellCap, "RAW_CELL_BOUND")
                                    reserve(5 + n)
                                    val raw = cur.getBlob(value)
                                    gate(raw != null && raw.size.toLong() == n, "RAW_BYTE_LENGTH")
                                    out.writeByte(if (cur.getString(tag) == "text") 3 else 4)
                                    out.writeInt(n.toInt()); out.write(raw!!)
                                }
                                else -> throw AssertionError("QA_ITEM_JOURNAL_RAW_UNEXPECTED_TYPE")
                            }
                        }
                    }
                    rows += bytes.toByteArray()
                }
                gate(rows.size == count, "RAW_CURSOR_COUNT_FINAL")
                rows.sortedWith(Comparator(::compareBytes))
            }
            TableWitness(spec, rows)
        }
    }

    private fun verifyRaw(before: List<TableWitness>, after: List<TableWitness>) {
        gate(before.size == tables.size && after.size == tables.size, "RAW_TABLE_COUNT")
        for (index in tables.indices) {
            val a = before[index]; val b = after[index]
            gate(a.spec == tables[index] && b.spec == tables[index] && a.rows.size == b.rows.size, "RAW_TABLE_SHAPE")
            gate(a.rows.indices.all { a.rows[it].contentEquals(b.rows[it]) }, "RAW_SIX_TABLES_SEQUENCE_CHANGED")
        }
    }
}
