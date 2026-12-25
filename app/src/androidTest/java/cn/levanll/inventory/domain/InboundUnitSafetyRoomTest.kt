package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.*
import cn.levanll.inventory.domain.recovery.*
import kotlinx.coroutines.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** Actual Room and InventoryService, private in-memory synthetic data only. */
class InboundUnitSafetyRoomTest {
    private val at = 1764979200123L
    private fun gate(ok: Boolean, stage: String) {
        if (!ok) throw AssertionError("QA_INBOUND_UNIT_ROOM_" + stage)
    }
    private fun withDb(test: suspend (AppDatabase) -> Unit) = runBlocking(Dispatchers.IO) {
        withTimeout(60_000) {
            val inst = InstrumentationRegistry.getInstrumentation()
            gate(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
                Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" && Build.MODEL == "sdk_gphone64_x86_64" &&
                Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
                inst.targetContext.packageName == "cn.levanll.inventory.next" &&
                (inst.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0, "IDENTITY")
            val db = Room.inMemoryDatabaseBuilder(inst.targetContext, AppDatabase::class.java).build()
            try { db.openHelper.writableDatabase; test(db) } finally { db.close() }
        }
    }
    private data class Seed(val cat: Long, val positive: Long, val zero: Long, val negative: Long, val separateZero: Long)
    private suspend fun seed(db: AppDatabase): Seed = db.withTransaction {
        val cat = db.categoryDao().insert(CategoryEntity(name = "QA Units", createdAt = at))
        suspend fun row(name: String, qty: Double, barcode: String?) : Long {
            val id = db.itemDao().insert(ItemEntity(name = name, spec = "QA lot", unit = "克",
                categoryId = cat, quantity = qty, barcode = barcode, lowThreshold = 1.0,
                note = "QA old metadata", createdAt = at, updatedAt = at))
            db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.IN, delta = 500.0,
                beforeQty = 0.0, afterQty = 500.0, createdAt = at))
            if (qty != 500.0) db.recordDao().insert(StockRecordEntity(itemId = id, type = RecType.OUT,
                delta = qty - 500.0, beforeQty = 500.0, afterQty = qty, createdAt = at + 1))
            return id
        }
        val positive = row("QA positive", 500.0, "QA-positive-code")
        val zero = row("QA zero", 0.0, "QA-zero-code")
        val negative = row("QA negative", -1.0, null)
        val separateZero = row("QA separate zero", 0.0, null)
        db.categoryDao().insertRule(CategoryRuleEntity(token = "QA fixed", categoryId = cat, updatedAt = at))
        db.categoryDao().insertMemo(FormMemoEntity(key = Constants.MEMO_LAST_UNIT, value = "件", updatedAt = at))
        db.categoryDao().insertMemo(FormMemoEntity(key = Constants.MEMO_LAST_CATEGORY, value = cat.toString(), updatedAt = at))
        db.categoryDao().insertMemo(FormMemoEntity(key = "QA-marker", value = "QA fixed", updatedAt = at))
        db.barcodeDao().insert(BarcodeMemoEntity(barcode = "QA-positive-code", name = "QA positive",
            categoryId = cat, updatedAt = at))
        Seed(cat, positive, zero, negative, separateZero)
    }
    private fun input(seed: Seed, name: String = "QA positive", unit: String = "瓶", qty: Double = 2.0,
        id: Long? = null, barcode: String? = null, separate: Boolean = false) =
        InboundInput(name, "QA lot", unit, qty, seed.cat, barcode = barcode, lowThreshold = 1.0,
            existingItemId = id, allowCreateSpec = separate)
    private suspend fun capture(db: AppDatabase) = RecoveryCapture(db).capture("QA-inbound-units", at)
    private suspend fun snapshot(db: AppDatabase) = RecoverySnapshotDecoderV1.decode(capture(db))
    private suspend fun error(code: String, call: suspend () -> InboundResult): AppException {
        try { call(); throw AssertionError("QA_INBOUND_UNIT_ROOM_UNEXPECTED_SAVE") }
        catch (e: AppException) { gate(e.code == code, "EXACT_REFUSAL_" + code); return e }
    }
    private suspend fun unchanged(db: AppDatabase, before: ByteArray, stage: String) =
        gate(before.contentEquals(capture(db)), stage)
    private fun receipt(e: AppException, id: Long, qty: Double) {
        gate(e.payload.keys == setOf("existingId", "existingQty", "unit") &&
            e.payload["existingId"] == id && e.payload["existingQty"] == qty && e.payload["unit"] == "克",
            "EXACT_DUPLICATE_RECEIPT")
    }
    private fun checkMemos(before: RecoverySnapshotV1, after: RecoverySnapshotV1, unit: String, cat: Long, now: Long) {
        val keys = setOf(Constants.MEMO_LAST_UNIT, Constants.MEMO_LAST_CATEGORY)
        gate(after.memos.filterNot { it.key in keys } == before.memos.filterNot { it.key in keys } &&
            after.memos.singleOrNull { it.key == Constants.MEMO_LAST_UNIT } == RecoveryFormMemoRow(Constants.MEMO_LAST_UNIT, unit, now) &&
            after.memos.singleOrNull { it.key == Constants.MEMO_LAST_CATEGORY } == RecoveryFormMemoRow(Constants.MEMO_LAST_CATEGORY, cat.toString(), now),
            "EXACT_ALLOWED_MEMOS")
    }
    private fun checkRecord(before: RecoverySnapshotV1, after: RecoverySnapshotV1, saved: InboundResult,
        from: Double, delta: Double, to: Double, now: Long, note: String? = null) {
        gate(saved.recordId == before.sequences.stockRecord + 1 && saved.quantityAfter == to &&
            after.sequences.stockRecord == saved.recordId && after.records.filter { it.id != saved.recordId } == before.records &&
            after.records.singleOrNull { it.id == saved.recordId } ==
            RecoveryStockRecordRow(saved.recordId, saved.itemId, RecType.IN, delta, from, to, null, null, note, null, now),
            "EXACT_NEW_RECORD")
    }
    private fun sameOther(before: RecoverySnapshotV1, after: RecoverySnapshotV1, id: Long, itemSeq: Long) {
        gate(before.categories == after.categories && before.rules == after.rules && before.barcodes == after.barcodes &&
            before.items.filter { it.id != id } == after.items.filter { it.id != id } &&
            after.sequences == before.sequences.copy(item = itemSeq, stockRecord = after.sequences.stockRecord),
            "OTHER_ROWS_AND_SEQUENCES")
    }

    @Test fun actualPositiveMismatchAndMatchingAppend() = withDb { db ->
        val seed = seed(db); val service = InventoryService(db)
        val before = capture(db)
        receipt(error(ErrCode.DUPLICATE_ITEM) { service.inbound(input(seed)) }, seed.positive, 500.0)
        unchanged(db, before, "POSITIVE_DUPLICATE_UNCHANGED")
        error(ErrCode.INBOUND_UNIT_MISMATCH) { service.inbound(input(seed, id = seed.positive)) }
        unchanged(db, before, "POSITIVE_MISMATCH_UNCHANGED")
        error(ErrCode.UNLINKED_DRAFT_CONFLICT) {
            service.inbound(input(seed, id = seed.positive).copy(blockedConflictBarcodes = setOf("QA-positive-code")))
        }
        unchanged(db, before, "BLOCKED_ACTUAL_ROW_PRECEDENCE")
        val old = snapshot(db); val row = old.items.single { it.id == seed.positive }
        val saved = service.inbound(input(seed, unit = "克", qty = 125.0, id = seed.positive))
        val after = snapshot(db); val changed = after.items.single { it.id == seed.positive }
        gate(saved.itemId == seed.positive && changed == row.copy(quantity = 625.0, updatedAt = changed.updatedAt),
            "POSITIVE_MATCHING_EXACT_ITEM")
        checkRecord(old, after, saved, 500.0, 125.0, 625.0, changed.updatedAt)
        checkMemos(old, after, "克", seed.cat, changed.updatedAt)
        sameOther(old, after, saved.itemId, old.sequences.item)
    }

    @Test fun actualZeroNegativeMismatchSeparateAndSameUnitRevival() = withDb { db ->
        val seed = seed(db); val service = InventoryService(db)
        val bytes = capture(db)
        for ((id, name, qty) in listOf(Triple(seed.zero,"QA zero",0.0), Triple(seed.negative,"QA negative",-1.0), Triple(seed.separateZero,"QA separate zero",0.0))) {
            receipt(error(ErrCode.DUPLICATE_ITEM) { service.inbound(input(seed, name = name)) }, id, qty)
            error(ErrCode.INBOUND_UNIT_MISMATCH) { service.inbound(input(seed, name = name, id = id)) }
            unchanged(db, bytes, "NONPOSITIVE_MISMATCH_UNCHANGED")
        }
        error(ErrCode.UNLINKED_DRAFT_CONFLICT) {
            service.inbound(input(seed, name = "QA zero").copy(blockedConflictBarcodes = setOf("QA-zero-code")))
        }
        error(ErrCode.BARCODE_ALREADY_LINKED) {
            service.inbound(input(seed, name = "QA zero", barcode = "QA-zero-code", separate = true))
        }
        unchanged(db, bytes, "ZERO_BARCODE_GUARDS")
        // Same-unit revival before separate creation avoids ambiguity among duplicate name/spec rows.
        val initial = snapshot(db); val zero = initial.items.single { it.id == seed.zero }
        val revived = service.inbound(input(seed, name = "QA zero", unit = "克", qty = 3.0))
        val afterRevive = snapshot(db); val current = afterRevive.items.single { it.id == seed.zero }
        gate(revived.itemId == seed.zero && current == zero.copy(quantity = 3.0, updatedAt = current.updatedAt),
            "ZERO_MATCHING_RETAINED_ID")
        checkRecord(initial, afterRevive, revived, 0.0, 3.0, 3.0, current.updatedAt, "Reused zeroed item")
        checkMemos(initial, afterRevive, "克", seed.cat, current.updatedAt)
        sameOther(initial, afterRevive, seed.zero, initial.sequences.item)
        val saved = service.inbound(input(seed, name = "QA separate zero", separate = true))
        val after = snapshot(db); val fresh = after.items.single { it.id == saved.itemId }
        gate(saved.itemId == afterRevive.sequences.item + 1 && fresh ==
            RecoveryItemRow(saved.itemId,"QA separate zero","QA lot","瓶",null,seed.cat,2.0,1.0,null,null,
                false,null,null,fresh.updatedAt,fresh.updatedAt,null), "EXPLICIT_SEPARATE_EXACT_NEW_ITEM")
        checkRecord(afterRevive, after, saved, 0.0, 2.0, 2.0, fresh.updatedAt)
        checkMemos(afterRevive, after, "瓶", seed.cat, fresh.updatedAt)
        sameOther(afterRevive, after, saved.itemId, saved.itemId)
    }

    @Test fun actualMalformedUnitQuantityAndTypedRefusal() = withDb { db ->
        val seed = seed(db); val service = InventoryService(db)
        val bytes = capture(db)
        for (qty in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            error(ErrCode.INVALID_ARG) { service.inbound(input(seed, qty = qty)) }
        }
        error(ErrCode.ITEM_NOT_FOUND) { service.inbound(input(seed, id = -1L)) }
        for (unit in listOf("", " ", "pack", "g", "克 ", "瓶\u202e")) {
            error(ErrCode.INBOUND_UNIT_UNVERIFIED) { service.inbound(input(seed, unit = unit)) }
        }
        unchanged(db, bytes, "MALFORMED_INPUT_NO_DML")
        for (unit in listOf("", "pack", "克 ", "瓶\u202e")) {
            db.withTransaction { db.itemDao().update(requireNotNull(db.itemDao().getById(seed.positive)).copy(unit = unit)) }
            val raw = rawWitness(db)
            val e = error(ErrCode.INBOUND_UNIT_UNVERIFIED) { service.inbound(input(seed, unit = "克")) }
            gate(e.payload.isEmpty(), "NO_MALFORMED_RECEIPT")
            error(ErrCode.INBOUND_UNIT_UNVERIFIED) { service.inbound(input(seed, unit = unit, id = seed.positive)) }
            verifyRaw(raw, rawWitness(db))
        }
        db.withTransaction {
            val item = requireNotNull(db.itemDao().getById(seed.positive))
            db.itemDao().update(item.copy(unit = "克", quantity = Double.POSITIVE_INFINITY))
        }
        val observed = requireNotNull(db.itemDao().getById(seed.positive))
        gate(observed.quantity == Double.POSITIVE_INFINITY, "OBSERVED_REAL_INFINITY")
        db.withTransaction {
            db.openHelper.readableDatabase.query("SELECT typeof(quantity),quantity FROM main.item WHERE id=?", arrayOf(seed.positive)).use { c ->
                gate(c.moveToFirst() && c.getString(0) == "real" && c.getType(1) == Cursor.FIELD_TYPE_FLOAT &&
                    c.getDouble(1) == Double.POSITIVE_INFINITY && !c.moveToNext(), "EXACT_OBSERVED_SQLITE_REAL_INFINITY")
            }
        }
        val raw = rawWitness(db)
        error(ErrCode.INBOUND_UNIT_UNVERIFIED) { service.inbound(input(seed, unit = "克", id = seed.positive)) }
        error(ErrCode.INBOUND_UNIT_UNVERIFIED) { service.inbound(input(seed, unit = "克")) }
        verifyRaw(raw, rawWitness(db))
        db.withTransaction { db.itemDao().softDelete(seed.positive, at + 10) }
        val deleted = rawWitness(db)
        error(ErrCode.ITEM_NOT_FOUND) { service.inbound(input(seed, unit = "克", id = seed.positive)) }
        verifyRaw(deleted, rawWitness(db))
    }

    @Test fun actualQueuedLiveUnitDriftAndExpiryPriority() = withDb { db ->
        val seed = seed(db); val service = InventoryService(db)
        val before = capture(db)
        error(ErrCode.EXPIRY_BATCH_CONFLICT) {
            service.inbound(input(seed, unit = "克", id = seed.positive).copy(expiryEnabled = true,
                productionDate = at, shelfLifeDays = 30))
        }
        unchanged(db, before, "SAME_UNIT_EXPIRY_UNCHANGED")
        val old = snapshot(db)
        coroutineScope {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val contenderEntered = CompletableDeferred<Unit>()
            val holder = async {
                db.withTransaction {
                    val item = requireNotNull(db.itemDao().getById(seed.positive))
                    db.itemDao().update(item.copy(unit = "瓶", updatedAt = at + 20))
                    entered.complete(Unit)
                    release.await()
                }
            }
            try {
                entered.await()
                val contender = async(start = CoroutineStart.UNDISPATCHED) {
                    contenderEntered.complete(Unit)
                    error(ErrCode.INBOUND_UNIT_MISMATCH) {
                        service.inbound(input(seed, unit = "克", id = seed.positive))
                    }
                }
                contenderEntered.await()
                gate(holder.isActive && !holder.isCompleted && !release.isCompleted && !contender.isCompleted,
                    "HELD_WRITER_CONTENDER_ENTERED")
                release.complete(Unit)
                holder.await()
                contender.await()
            } finally { release.complete(Unit); if (!holder.isCompleted) holder.cancelAndJoin() }
        }
        val after = snapshot(db)
        val expected = old.copy(items = old.items.map {
            if (it.id == seed.positive) it.copy(unit = "瓶", updatedAt = at + 20) else it
        })
        gate(after == expected, "ONLY_EXPLICIT_WRITER_CHANGED")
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
                                else -> throw AssertionError("QA_INBOUND_UNIT_ROOM_RAW_UNEXPECTED_TYPE")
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
