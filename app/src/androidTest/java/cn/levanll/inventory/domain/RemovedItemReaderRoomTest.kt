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

/** Disposable in-memory Room only. No real app database, release, stock operations or raw data output. */
class RemovedItemReaderRoomTest {
    private val at = 1764979200000L
    private val earlier = 1761868800000L

    private fun gate(ok: Boolean, stage: String) {
        if (!ok) throw AssertionError("QA_REMOVED_ITEM_" + stage)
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

    private suspend fun item(
        db: AppDatabase, deletedAt: Long? = null, name: String = "QA Same",
        spec: String = "QA Spec", quantity: Double = 0.0, updatedAt: Long = at
    ): Long = db.itemDao().insert(ItemEntity(name = name, spec = spec, unit = "件",
        barcode = "QA-HIDDEN", note = "QA-HIDDEN-NOTE", imageUri = "content://qa/opaque",
        quantity = quantity, createdAt = earlier, updatedAt = updatedAt, deletedAt = deletedAt))

    private suspend fun canonical(db: AppDatabase): ByteArray =
        RecoveryCapture(db).capture("synthetic-removed-items", at)

    private fun verifyCanonical(before: ByteArray, after: ByteArray) =
        gate(before.contentEquals(after), "CANONICAL_SIX_TABLES_SEQUENCE_CHANGED")

    private fun ready(result: RemovedItemObservation): RemovedItemWindow {
        gate(result is RemovedItemObservation.Ready, "EXPECTED_READY")
        return (result as RemovedItemObservation.Ready).window
    }

    private fun checkWindow(result: RemovedItemObservation, expected: List<RemovedItemRow>, more: Boolean) {
        val window = ready(result)
        gate(window.rows == expected && window.hasMoreMatchingRowsObserved == more, "EXACT_PREFIX_AND_LOOKAHEAD")
    }

    @Test fun actualRetainedGlobalPrefixAndTiesReadOnly() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                val active = item(db, quantity = 2.0, updatedAt = Long.MAX_VALUE)
                item(db, quantity = 0.0, updatedAt = Long.MAX_VALUE)
                db.recordDao().insert(StockRecordEntity(itemId = active, type = "IN", delta = 2.0,
                    beforeQty = 0.0, afterQty = 2.0, createdAt = at, note = "QA-HISTORY-NOT-SELECTED"))
                val reader = RemovedItemReader(db)
                suspend fun observe(expected: List<RemovedItemRow>, more: Boolean) {
                    val before = canonical(db)
                    checkWindow(reader.observe(), expected, more)
                    verifyCanonical(before, canonical(db))
                }
                observe(emptyList(), false)
                val oldest = item(db, deletedAt = Long.MIN_VALUE)
                observe(listOf(RemovedItemRow(oldest, "QA Same", "QA Spec", Long.MIN_VALUE)), false)
                // Expected chronology comes from assigned timestamps and known insert identities.
                val mid = db.withTransaction { (1..47).map { i -> item(db, deletedAt = i.toLong() - 24L) } }
                val earlierTie = item(db, deletedAt = Long.MAX_VALUE)
                val laterTie = item(db, deletedAt = Long.MAX_VALUE)
                val fifty = listOf(
                    RemovedItemRow(laterTie, "QA Same", "QA Spec", Long.MAX_VALUE),
                    RemovedItemRow(earlierTie, "QA Same", "QA Spec", Long.MAX_VALUE)
                ) + mid.asReversed().mapIndexed { index, id ->
                    RemovedItemRow(id, "QA Same", "QA Spec", 23L - index)
                } + RemovedItemRow(oldest, "QA Same", "QA Spec", Long.MIN_VALUE)
                gate(fifty.size == 50 && fifty.any { it.deletedAtMillis < 0L }, "FIXTURE_EXACT_FIFTY")
                observe(fifty, false)
                val newest = item(db, deletedAt = Long.MAX_VALUE)
                val fiftyOne = listOf(RemovedItemRow(newest, "QA Same", "QA Spec", Long.MAX_VALUE)) + fifty
                observe(fiftyOne.take(50), true)
                val another = item(db, deletedAt = Long.MAX_VALUE, name = "QA Other", spec = "")
                val fiftyTwo = listOf(RemovedItemRow(another, "QA Other", "", Long.MAX_VALUE)) + fiftyOne
                observe(fiftyTwo.take(50), true)
            }
        }
    }

    private data class CorruptCase(val statement: String, val column: String,
        val expectedType: String, val byteLength: Long? = null, val expectedHex: String? = null)

    private fun verifyCorrupt(sql: SupportSQLiteDatabase, id: Long, case: CorruptCase) {
        // Only fixed QA fixture column names/statements are used here.
        val col = quote(case.column)
        sql.query("SELECT typeof($col),length(CAST($col AS BLOB)),CASE WHEN typeof($col) IN ('text','blob') THEN hex(CAST($col AS BLOB)) END FROM main.item WHERE id=?",
            arrayOf(id)).use { c ->
            gate(c.moveToFirst() && c.getType(0) == Cursor.FIELD_TYPE_STRING &&
                c.getString(0) == case.expectedType, "MALFORMED_SEED_ACTUAL_TYPE")
            case.byteLength?.let { gate(c.getType(1) == Cursor.FIELD_TYPE_INTEGER && c.getLong(1) == it,
                "MALFORMED_SEED_ACTUAL_LENGTH") }
            case.expectedHex?.let { gate(c.getType(2) == Cursor.FIELD_TYPE_STRING && c.getString(2) == it,
                "MALFORMED_SEED_ACTUAL_BYTES") }
            gate(!c.moveToNext(), "MALFORMED_SEED_SINGLE_ROW")
        }
    }

    @Test fun actualBoundedTextAndMalformedSelectedLookahead() = runBlocking(Dispatchers.IO) {
        withTimeout(150_000) {
            withDb { db ->
                val exact = "😀".repeat(1024)
                val raw = " \r\n\u0000e\u0301😀 "
                val a = item(db, at, exact, raw)
                val b = item(db, at, "", exact)
                db.withTransaction {
                    val sql = db.openHelper.readableDatabase
                    for (id in listOf(a, b)) {
                        sql.query("SELECT typeof(name),length(CAST(name AS BLOB)),typeof(spec),length(CAST(spec AS BLOB)) FROM main.item WHERE id=?",
                            arrayOf(id)).use { c ->
                            val nameBytes = if (id == a) 4096L else 0L
                            val specBytes = if (id == a) raw.toByteArray(Charsets.UTF_8).size.toLong() else 4096L
                            gate(c.moveToFirst() && c.getString(0) == "text" && c.getType(1) == Cursor.FIELD_TYPE_INTEGER &&
                                c.getLong(1) == nameBytes && c.getString(2) == "text" &&
                                c.getType(3) == Cursor.FIELD_TYPE_INTEGER && c.getLong(3) == specBytes &&
                                !c.moveToNext(), "EXACT_SEEDED_UTF8_BYTE_LENGTH")
                        }
                    }
                }
                val before = canonical(db)
                checkWindow(RemovedItemReader(db).observe(), listOf(
                    RemovedItemRow(b, "", exact, at), RemovedItemRow(a, exact, raw, at)), false)
                verifyCanonical(before, canonical(db))
            }
            val cases = listOf(
                CorruptCase("UPDATE main.item SET name=printf('%04097d',0) WHERE id=?", "name", "text", 4097L),
                CorruptCase("UPDATE main.item SET spec=printf('%04097d',0) WHERE id=?", "spec", "text", 4097L),
                CorruptCase("UPDATE main.item SET name=CAST(X'80' AS TEXT) WHERE id=?", "name", "text", 1L, "80"),
                CorruptCase("UPDATE main.item SET spec=CAST(X'80' AS TEXT) WHERE id=?", "spec", "text", 1L, "80"),
                CorruptCase("UPDATE main.item SET name=X'41' WHERE id=?", "name", "blob", 1L, "41"),
                CorruptCase("UPDATE main.item SET spec=X'41' WHERE id=?", "spec", "blob", 1L, "41"),
                CorruptCase("UPDATE main.item SET deleted_at='QA_invalid' WHERE id=?", "deleted_at", "text", 10L),
                CorruptCase("UPDATE main.item SET deleted_at=0.5 WHERE id=?", "deleted_at", "real"),
                CorruptCase("UPDATE main.item SET deleted_at=X'01' WHERE id=?", "deleted_at", "blob", 1L, "01")
            )
            for (case in cases) withDb { db ->
                val id = item(db, at)
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.execSQL(case.statement, arrayOf(id))
                    verifyCorrupt(sql, id, case)
                }
                val before = rawWitness(db)
                gate(RemovedItemReader(db).observe() === RemovedItemObservation.Unsupported, "MALFORMED_NOT_EMPTY_OR_PARTIAL")
                verifyRaw(before, rawWitness(db))
            }
            // A malformed selected 51st must invalidate the whole observation.
            // A malformed older 52nd is intentionally outside the bounded validation.
            for (count in listOf(51, 52)) withDb { db ->
                val ids = db.withTransaction { (1..count).map { index -> item(db, at + index) } }
                val case = CorruptCase("UPDATE main.item SET name=CAST(X'80' AS TEXT) WHERE id=?", "name", "text", 1L, "80")
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.execSQL(case.statement, arrayOf(ids.first()))
                    verifyCorrupt(sql, ids.first(), case)
                    // Independent exact fixture ordering: first inserted oldest timestamp,
                    // all later known IDs and assigned timestamps strictly higher.
                    sql.query("SELECT id,deleted_at FROM main.item ORDER BY deleted_at ASC,id ASC").use { c ->
                        gate(c.count == count, "LOOKAHEAD_SEED_COUNT")
                        for ((i, id) in ids.withIndex()) {
                            gate(c.moveToNext() && c.getLong(0) == id && c.getLong(1) == at + i + 1,
                                "LOOKAHEAD_SEED_ORDER")
                        }
                        gate(!c.moveToNext(), "LOOKAHEAD_SEED_END")
                    }
                }
                val before = rawWitness(db)
                val result = RemovedItemReader(db).observe()
                if (count == 51) gate(result === RemovedItemObservation.Unsupported, "MALFORMED_51ST_FAIL_CLOSED")
                else checkWindow(result, ids.asReversed().take(50).mapIndexed { i, id ->
                    RemovedItemRow(id, "QA Same", "QA Spec", at + count - i)
                }, true)
                verifyRaw(before, rawWitness(db))
            }
            // Invalid bytes in unselected private fields must not be inspected.
            withDb { db ->
                val id = item(db, at)
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    for (field in listOf("note", "barcode", "image_uri")) {
                        val case = CorruptCase("UPDATE main.item SET ${quote(field)}=CAST(X'80' AS TEXT) WHERE id=?",
                            field, "text", 1L, "80")
                        sql.execSQL(case.statement, arrayOf(id))
                        verifyCorrupt(sql, id, case)
                    }
                }
                val before = rawWitness(db)
                checkWindow(RemovedItemReader(db).observe(), listOf(RemovedItemRow(id, "QA Same", "QA Spec", at)), false)
                verifyRaw(before, rawWitness(db))
            }
        }
    }

    private fun verifyShadow(sql: SupportSQLiteDatabase, mainId: Long) {
        sql.query("SELECT id FROM temp.item").use { c ->
            gate(c.moveToFirst() && c.getLong(0) == 987654L && !c.moveToNext(), "TEMP_SHADOW_PRESENT")
        }
        sql.query("SELECT id FROM item").use { c ->
            gate(c.moveToFirst() && c.getLong(0) == 987654L && !c.moveToNext(), "UNQUALIFIED_SHADOW")
        }
        sql.query("SELECT id FROM main.item").use { c ->
            gate(c.moveToFirst() && c.getLong(0) == mainId && !c.moveToNext(), "MAIN_ITEM_DISTINCT")
        }
    }

    private fun verifyView(sql: SupportSQLiteDatabase, id: Long) {
        sql.query("SELECT type,rootpage FROM main.sqlite_master WHERE name COLLATE BINARY='item'").use { c ->
            gate(c.moveToFirst() && c.getType(0) == Cursor.FIELD_TYPE_STRING &&
                c.getString(0) == "view" && c.getType(1) == Cursor.FIELD_TYPE_INTEGER &&
                c.getLong(1) == 0L && !c.moveToNext(), "MAIN_VIEW_IDENTITY")
        }
        sql.query("SELECT id,deleted_at FROM main.item").use { c ->
            gate(c.moveToFirst() && c.getLong(0) == id && c.getLong(1) == at && !c.moveToNext(),
                "MAIN_VIEW_COMPATIBLE_ROWS")
        }
    }

    @Test fun actualMainTableQualificationAndUnsupportedIdentity() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                val mainId = item(db, at)
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.execSQL("CREATE TEMP TABLE item(id INTEGER PRIMARY KEY,name TEXT,spec TEXT,deleted_at INTEGER)")
                    sql.execSQL("INSERT INTO temp.item VALUES(987654,'QA Shadow','',1)")
                    verifyShadow(sql, mainId)
                }
                // Room in-memory transaction connection: prove shadow presence in
                // independent transactions around the actual reader, not a
                // claim that the reader queried temp or that all DBs share one connection.
                val before = rawWitness(db)
                db.withTransaction { verifyShadow(db.openHelper.readableDatabase, mainId) }
                checkWindow(RemovedItemReader(db).observe(),
                    listOf(RemovedItemRow(mainId, "QA Same", "QA Spec", at)), false)
                db.withTransaction { verifyShadow(db.openHelper.readableDatabase, mainId) }
                verifyRaw(before, rawWitness(db))
            }
            withDb { db ->
                val id = item(db, at)
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    // Synthetic-only ordinary table renamed; a compatible view
                    // exposes its exact fields. Do not reopen or migrate this DB.
                    sql.execSQL("ALTER TABLE main.item RENAME TO qa_removed_identity_source")
                    val columns = tables.single { it.name == "item" }.columns.joinToString(",") { quote(it) }
                    sql.execSQL("CREATE VIEW main.item AS SELECT $columns FROM main.qa_removed_identity_source")
                    verifyView(sql, id)
                }
                val before = rawWitness(db)
                gate(RemovedItemReader(db).observe() === RemovedItemObservation.Unsupported, "VIEW_REFUSED_NOT_EMPTY")
                db.withTransaction { verifyView(db.openHelper.readableDatabase, id) }
                verifyRaw(before, rawWitness(db))
            }
            withDb { db ->
                item(db, at)
                db.withTransaction { db.openHelper.writableDatabase.execSQL("PRAGMA main.user_version=3") }
                suspend fun version() = db.withTransaction {
                    db.openHelper.readableDatabase.query("PRAGMA main.user_version").use { c ->
                        gate(c.moveToFirst() && c.getType(0) == Cursor.FIELD_TYPE_INTEGER && c.getLong(0) == 3L &&
                            !c.moveToNext(), "WRONG_VERSION_OBSERVED")
                    }
                }
                version()
                val before = rawWitness(db)
                gate(RemovedItemReader(db).observe() === RemovedItemObservation.Unsupported, "VERSION_REFUSED_NOT_EMPTY")
                version()
                verifyRaw(before, rawWitness(db))
            }
        }
    }

    @Test fun actualTransactionOwnershipAndCancellation() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            val unopened = newDb()
            try {
                gate(!unopened.isOpen && RemovedItemReader(unopened).observe() === RemovedItemObservation.ReadFailed &&
                    !unopened.isOpen, "UNOPENED_READ_FAILED")
            } finally { unopened.close() }
            withDb { db ->
                val id = item(db, at)
                val reader = RemovedItemReader(db)
                val before = canonical(db)
                db.withTransaction {
                    gate(reader.observe() === RemovedItemObservation.ReadFailed, "NESTED_REFUSED")
                    gate(withContext(Dispatchers.Default) { reader.observe() } === RemovedItemObservation.ReadFailed,
                        "INHERITED_NESTED_REFUSED")
                }
                coroutineScope {
                    val held = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    val holder = async {
                        db.withTransaction {
                            gate(held.complete(Unit), "HELD_ENTERED_ONCE")
                            withTimeout(30_000) { release.await() }
                        }
                    }
                    withTimeout(30_000) { held.await() }
                    val live = async(start = CoroutineStart.UNDISPATCHED) { reader.observe() }
                    val cancelled = async(start = CoroutineStart.UNDISPATCHED) { reader.observe() }
                    try {
                        gate(holder.isActive && !holder.isCompleted && !release.isCompleted &&
                            !live.isCompleted && !cancelled.isCompleted, "HELD_TRANSACTION_BLOCKS_BOTH")
                        cancelled.cancel()
                        gate(holder.isActive && !holder.isCompleted && !release.isCompleted,
                            "HELD_STILL_ACTIVE_BEFORE_RELEASE")
                    } finally {
                        gate(release.complete(Unit), "HELD_RELEASE_ONCE")
                    }
                    withTimeout(30_000) { holder.await() }
                    gate(holder.isCompleted && !holder.isCancelled, "HELD_RELEASED_SUCCESS")
                    try {
                        cancelled.await()
                        throw AssertionError("QA_REMOVED_ITEM_CANCEL_RETURNED")
                    } catch (_: CancellationException) {
                        gate(cancelled.isCancelled, "CANCELLATION_PROPAGATED")
                    }
                    checkWindow(live.await(), listOf(RemovedItemRow(id, "QA Same", "QA Spec", at)), false)
                }
                verifyCanonical(before, canonical(db))
            }
            val closed = newDb()
            closed.openHelper.writableDatabase
            closed.close()
            gate(!closed.isOpen && RemovedItemReader(closed).observe() === RemovedItemObservation.ReadFailed &&
                !closed.isOpen, "CLOSED_READ_FAILED")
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
        sql.query("PRAGMA main.encoding").use { cur ->
            gate(cur.moveToFirst() && cur.getString(0) == "UTF-8" && !cur.moveToNext(), "RAW_UTF8")
        }
        var remaining = aggregateCap
        fun reserve(bytes: Long) {
            gate(bytes >= 0 && bytes <= remaining, "RAW_AGGREGATE_BOUND")
            remaining -= bytes
        }
        tables.map { spec ->
            val names = mutableListOf<String>()
            sql.query("PRAGMA main.table_info(${quote(spec.name)})").use { cur ->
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
            val rows = sql.query("SELECT $projection FROM main.${quote(spec.name)} LIMIT ?", arrayOf(spec.cap + 1)).use { cur ->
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
                                else -> throw AssertionError("QA_REMOVED_ITEM_RAW_UNEXPECTED_TYPE")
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
