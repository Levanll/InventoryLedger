package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.os.Build
import androidx.room.Room
import androidx.room.RoomDatabase
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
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
class HierarchySelectedStockRoomTest {
    private val at = 1764979200000L
    private val earlier = 1761868800000L

    private fun gate(ok: Boolean, stage: String) {
        if (!ok) throw AssertionError("QA_HIERARCHY_STOCK_" + stage)
    }

    private fun newDb(probe: QueryProbe? = null): AppDatabase {
        val inst = InstrumentationRegistry.getInstrumentation()
        gate(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            inst.targetContext.packageName == "cn.levanll.inventory.next" &&
            (inst.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0, "DISPOSABLE_IDENTITY")
        val builder = Room.inMemoryDatabaseBuilder(inst.targetContext, AppDatabase::class.java)
        if (probe != null) builder.setQueryCallback(RoomDatabase.QueryCallback { sql, _ -> probe.observe(sql) }, Executor { it.run() })
        return builder.build()
    }

    private suspend fun withDb(probe: QueryProbe? = null, block: suspend (AppDatabase) -> Unit) {
        val db = newDb(probe)
        try {
            db.openHelper.writableDatabase
            block(db)
        } finally { db.close() }
    }

    private class QueryProbe {
        private val armed = AtomicBoolean(false)
        private val active = AtomicInteger()
        private val used = AtomicInteger()
        private val failUsed = AtomicBoolean(false)
        fun observe(sql: String) {
            if (!armed.get() || !sql.contains("FROM item i")) return
            if (sql.contains("i.quantity > 0")) active.incrementAndGet()
            if (sql.contains("i.quantity <= 0")) {
                used.incrementAndGet()
                if (failUsed.compareAndSet(true, false)) throw SQLiteException("QA_SYNTHETIC_SECOND_READ_REFUSAL")
            }
        }
        fun start(injectFailure: Boolean = false) {
            active.set(0); used.set(0); failUsed.set(injectFailure); armed.set(true)
        }
        fun stop(): Pair<Int, Int> { armed.set(false); failUsed.set(false); return active.get() to used.get() }
    }

    private suspend fun category(db: AppDatabase, name: String, parent: Long? = null,
                                 depth: Int = 1, sort: Int = 100): Long =
        db.categoryDao().insert(CategoryEntity(name = name, parentId = parent, depth = depth,
            sort = sort, createdAt = earlier))

    private suspend fun item(db: AppDatabase, cat: Long?, name: String = "QA Item",
                             spec: String = "", code: String? = null, qty: Double = 1.0,
                             deleted: Boolean = false): Long =
        db.itemDao().insert(ItemEntity(name = name, spec = spec, barcode = code, categoryId = cat,
            quantity = qty, createdAt = earlier, updatedAt = at, deletedAt = if (deleted) at else null))

    private fun ready(result: HierarchyStockObservation): HierarchyStockObservation.Ready {
        gate(result is HierarchyStockObservation.Ready, "EXPECTED_READY")
        return result as HierarchyStockObservation.Ready
    }

    private suspend fun scope(reader: CategoryHierarchyReader, id: Long): HierarchyStockScope {
        val observed = reader.observe()
        gate(observed is CategoryHierarchyObservation.Ready, "EXPECTED_GRAPH")
        val chosen = (observed as CategoryHierarchyObservation.Ready).hierarchy.select(id)
        gate(chosen is HierarchySelection.Ready, "EXPECTED_SCOPE")
        return requireNotNull(HierarchyStockScope.create(id, (chosen as HierarchySelection.Ready).selected.path))
    }

    private suspend fun canonical(db: AppDatabase): ByteArray =
        RecoveryCapture(db).capture("synthetic-hierarchy-stock", at)

    private fun verifyCanonical(before: ByteArray, after: ByteArray) =
        gate(before.contentEquals(after), "CANONICAL_SIX_TABLES_SEQUENCE_CHANGED")

    private fun exact(result: HierarchyStockObservation.Ready, active: List<Long>, used: List<Long>, more: Boolean = false) {
        gate(result.active.rows.size == active.size && result.active.rows.map { it.id }.toSet() == active.toSet() &&
            result.usedUp.size == used.size && result.usedUp.map { it.id }.toSet() == used.toSet() &&
            result.active.hasMore == more, "EXACT_SCOPED_ITEM_IDS")
    }

    @Test fun actualExactScopeKeywordBarcodeAndLegacyRemainReadOnly() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                val root = category(db, "QA-Root")
                val child = category(db, "QA-Child", root, 2)
                val leaf = category(db, "QA-Leaf", child, 3)
                val sibling = category(db, "QA-Sibling", root, 2)
                val other = category(db, "QA-Other")
                val otherChild = category(db, "QA-Child", other, 2)
                val zeroOnly = category(db, "QA-ZeroOnly")
                val direct = item(db, child, "QA literal %_!")
                val spec = item(db, leaf, spec = "QA literal %_!")
                val exactCode = item(db, leaf, code = "00123")
                val prefixCode = item(db, leaf, code = "00123a")
                val unicodeCode = item(db, leaf, code = "ÄBC")
                val lowerCode = item(db, leaf, code = "äBC")
                val wildcardDecoy = item(db, leaf, name = "QA literal abc")
                val zero = item(db, child, code = "00123", qty = 0.0)
                val negative = item(db, leaf, spec = "QA literal %_!", qty = -1.0)
                val outside = item(db, sibling, name = "QA literal %_!", code = "00123")
                val rootDirect = item(db, root)
                item(db, otherChild, code = "00123")
                item(db, leaf, code = "00123", deleted = true)
                item(db, null, code = "00123")
                val retained = item(db, zeroOnly, qty = 0.0)
                val before = canonical(db)
                val reader = CategoryHierarchyReader(db)
                val rootScope = scope(reader, root)
                val chosen = scope(reader, child)
                val leafScope = scope(reader, leaf)
                val zeroScope = scope(reader, zeroOnly)
                val childActive = listOf(direct, spec, exactCode, prefixCode, unicodeCode, lowerCode, wildcardDecoy)
                val childUsed = listOf(zero, negative)
                suspend fun observe(s: HierarchyStockScope, text: String = "") = ready(reader.observeSelectedStock(s, text, 100))
                val all = observe(chosen)
                exact(all, childActive, childUsed)
                exact(observe(rootScope), childActive + outside + rootDirect, childUsed)
                exact(observe(leafScope), childActive - direct, listOf(negative))
                exact(observe(zeroScope), emptyList(), listOf(retained))
                exact(observe(chosen, "%_!"), listOf(direct, spec), listOf(negative))
                exact(observe(chosen, "00123"), listOf(exactCode), listOf(zero))
                exact(observe(chosen, "ÄBC"), listOf(unicodeCode), emptyList())
                exact(observe(chosen, "äBC"), listOf(lowerCode), emptyList())
                exact(observe(chosen, "0012"), emptyList(), emptyList())
                exact(observe(chosen, " 00123"), emptyList(), emptyList())
                exact(observe(chosen, " "), listOf(direct, spec, wildcardDecoy, exactCode, prefixCode, unicodeCode, lowerCode), childUsed)
                // Legacy contrast is supplemental to the independent ID oracle.
                val legacy = InventoryService(db)
                for (kw in listOf("", "%_!", "00123", "ÄBC", "0012", " 00123")) {
                    val current = observe(chosen, kw)
                    val old = legacy.searchWindow(kw, child, 100)
                    val oldUsed = legacy.listUsedUp(kw, child)
                    gate(current.active.rows.map { it.id } == old.rows.map { it.id } &&
                        current.active.hasMore == old.hasMore &&
                        current.usedUp.map { it.id }.toSet() == oldUsed.map { it.id }.toSet(), "LEGACY_MATCHING_CONTRAST")
                }
                verifyCanonical(before, canonical(db))
            }
        }
    }

    @Test fun actualFiveHundredBoundCategoryBindingsAndPrefixRemainReadOnly() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                val categories = db.withTransaction {
                    val root = category(db, "QA-Root")
                    listOf(root) + (1..499).map { category(db, "QA-Child-$it", root, 2, it) }
                }
                val root = categories.first()
                val last = categories.last()
                val reader = CategoryHierarchyReader(db)
                val chosen = scope(reader, root)
                val ids = db.withTransaction {
                    (1..500).map { index ->
                        item(db, last, name = if (index <= 100) "QA exact100" else "QA rest",
                            spec = if (index <= 101) "QA exact101" else "")
                    }
                }
                val zeroRoot = item(db, root, qty = 0.0)
                val zeroLast = item(db, last, qty = 0.0)
                item(db, null)
                val before = canonical(db)
                suspend fun observe(kw: String, limit: Int) = ready(reader.observeSelectedStock(chosen, kw, limit))
                val all500 = observe("", 500)
                gate(all500.active.rows.map { it.id } == ids && !all500.active.hasMore, "EXACT_500_ORDER")
                exact(all500, ids, listOf(zeroRoot, zeroLast))
                gate(observe("exact100", 100).active.rows.map { it.id } == ids.take(100) &&
                    !observe("exact100", 100).active.hasMore, "EXACT_100_NO_MORE")
                val hundred = observe("exact101", 100)
                gate(hundred.active.rows.map { it.id } == ids.take(100) && hundred.active.hasMore &&
                    hundred.usedUp.isEmpty(), "EXACT_101_LOOKAHEAD")
                val twoHundred = observe("exact101", 200)
                gate(twoHundred.active.rows.map { it.id } == ids.take(101) && !twoHundred.active.hasMore,
                    "FRESH_PREFIX_101")
                verifyCanonical(before, canonical(db))
                val extra = item(db, last)
                val afterSeed = canonical(db)
                val capped = observe("", 500)
                gate(capped.active.rows.map { it.id } == ids && capped.active.rows.none { it.id == extra } &&
                    capped.active.hasMore, "EXACT_501_LOOKAHEAD")
                exact(capped, ids, listOf(zeroRoot, zeroLast), true)
                verifyCanonical(afterSeed, canonical(db))
            }
        }
    }

    @Test fun actualFreshPathIdentityDriftAndMalformedGraphFailClosed() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            val probe = QueryProbe()
            withDb(probe) { db ->
                val root = category(db, "QA-Root")
                val child = category(db, "QA-Child", root, 2)
                val other = category(db, "QA-Other")
                val reader = CategoryHierarchyReader(db)
                val chosen = scope(reader, child)
                val original = item(db, child)
                suspend fun observed(expectedQueries: Pair<Int, Int>, expected: HierarchyStockObservation? = null,
                                     request: HierarchyStockScope? = chosen, limit: Int = 100,
                                     injectSecondReadFailure: Boolean = false): HierarchyStockObservation {
                    probe.start(injectSecondReadFailure)
                    val result: HierarchyStockObservation
                    var seen = 0 to 0
                    try { result = reader.observeSelectedStock(request, "", limit) }
                    finally { seen = probe.stop() }
                    gate(seen == expectedQueries, "EXACT_ITEM_QUERY_CALLBACK_COUNTS")
                    if (expected != null) gate(result === expected, "TYPED_REFUSAL")
                    return result
                }
                val initial = canonical(db)
                exact(ready(observed(1 to 1)), listOf(original), emptyList())
                observed(0 to 0, HierarchyStockObservation.InvalidRequest, request = null)
                observed(0 to 0, HierarchyStockObservation.InvalidRequest, limit = 101)
                // This is an explicitly injected fixture callback exception on the
                // second DAO query attempt, not a claim of real storage failure.
                observed(1 to 1, HierarchyStockObservation.ReadFailed, injectSecondReadFailure = true)
                exact(ready(observed(1 to 1)), listOf(original), emptyList())
                verifyCanonical(initial, canonical(db))
                val newLeaf = category(db, "QA-NewLeaf", child, 3)
                val newly = item(db, newLeaf)
                val retained = item(db, newLeaf, qty = 0.0)
                db.categoryDao().updateSort(child, -20) // fixture only
                val afterAddition = canonical(db)
                exact(ready(observed(1 to 1)), listOf(original, newly), listOf(retained))
                verifyCanonical(afterAddition, canonical(db))

                db.categoryDao().rename(root, "QA-Renamed")
                val renamed = canonical(db)
                observed(0 to 0, HierarchyStockObservation.SelectionUnavailable)
                verifyCanonical(renamed, canonical(db))
                db.categoryDao().rename(root, "QA-Root")
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE category SET parent_id=? WHERE id=?", arrayOf(other, child))
                }
                val moved = canonical(db)
                observed(0 to 0, HierarchyStockObservation.SelectionUnavailable)
                verifyCanonical(moved, canonical(db))
                val movedScope = scope(reader, child)
                exact(ready(observed(1 to 1, request = movedScope)), listOf(original, newly), listOf(retained))
                // Separate disappearing leaf with no assigned items; other graph valid.
                val temporary = category(db, "QA-Temporary", other, 2)
                val gone = scope(reader, temporary)
                db.categoryDao().deleteById(temporary)
                val removed = canonical(db)
                observed(0 to 0, HierarchyStockObservation.SelectionUnavailable, request = gone)
                verifyCanonical(removed, canonical(db))
                val malformed = category(db, "QA-Malformed")
                db.withTransaction {
                    db.openHelper.writableDatabase.execSQL("UPDATE category SET name=CAST(X'80' AS TEXT) WHERE id=?", arrayOf(malformed))
                }
                val raw = rawWitness(db)
                observed(0 to 0, HierarchyStockObservation.Unsupported, request = movedScope)
                verifyRaw(raw, rawWitness(db))
            }
            withDb { db ->
                val root = category(db, "QA-Root")
                val reader = CategoryHierarchyReader(db)
                val chosen = scope(reader, root)
                db.withTransaction { (1..500).forEach { category(db, "QA-Cat-$it") } }
                val before = canonical(db)
                gate(reader.observeSelectedStock(chosen, "", 100) === HierarchyStockObservation.TooManyCategories,
                    "GRAPH_CAP_NOT_EMPTY")
                verifyCanonical(before, canonical(db))
            }
            withDb { db ->
                val root = category(db, "QA-Root")
                val reader = CategoryHierarchyReader(db)
                val chosen = scope(reader, root)
                db.withTransaction { repeat(256) { category(db, "x".repeat(4096)) } }
                val before = rawWitness(db)
                gate(reader.observeSelectedStock(chosen, "", 100) === HierarchyStockObservation.TooMuchCategoryText,
                    "GRAPH_TEXT_CAP_NOT_EMPTY")
                verifyRaw(before, rawWitness(db))
            }
        }
    }

    @Test fun actualNestedCancellationAndHeldWriterCoherentPair() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            val valid = requireNotNull(HierarchyStockScope.create(1L, listOf(HierarchyPathSegment(1L, "QA"))))
            val unopened = newDb()
            try {
                gate(!unopened.isOpen && CategoryHierarchyReader(unopened).observeSelectedStock(valid, "", 100) ===
                    HierarchyStockObservation.ReadFailed && !unopened.isOpen, "UNOPENED_REFUSED")
            } finally { unopened.close() }
            withDb { db ->
                val root = category(db, "QA-Root")
                val other = category(db, "QA-Other")
                val child = category(db, "QA-Child", other, 2)
                val reader = CategoryHierarchyReader(db)
                val chosen = scope(reader, root)
                val old = item(db, root)
                val enteringActive = item(db, child)
                val enteringUsed = item(db, child, qty = 0.0)
                val initial = canonical(db)
                db.withTransaction {
                    gate(reader.observeSelectedStock(chosen, "", 100) === HierarchyStockObservation.ReadFailed, "NESTED_REFUSED")
                    gate(withContext(Dispatchers.Default) { reader.observeSelectedStock(chosen, "", 100) } ===
                        HierarchyStockObservation.ReadFailed, "INHERITED_NESTED_REFUSED")
                }
                verifyCanonical(initial, canonical(db))
                exact(ready(reader.observeSelectedStock(chosen, "", 100)), listOf(old), emptyList())
                coroutineScope {
                    val held = CompletableDeferred<List<TableWitness>>()
                    val release = CompletableDeferred<Unit>()
                    val writer = async {
                        db.withTransaction {
                            // Explicit synthetic control: move child under root and change
                            // old item's quantity. No real stock action/service call.
                            val sql = db.openHelper.writableDatabase
                            sql.execSQL("UPDATE category SET parent_id=? WHERE id=?", arrayOf(root, child))
                            sql.execSQL("UPDATE item SET quantity=0 WHERE id=?", arrayOf(old))
                            held.complete(rawWitness(db)) // test-only nested witness of expected writer state
                            release.await()
                        }
                    }
                    val expectedAfterWriter = held.await()
                    val live = async(start = CoroutineStart.UNDISPATCHED) { reader.observeSelectedStock(chosen, "", 100) }
                    val cancelled = async(start = CoroutineStart.UNDISPATCHED) { reader.observeSelectedStock(chosen, "", 100) }
                    try {
                        gate(!live.isCompleted && !cancelled.isCompleted, "HELD_WRITER_BLOCKS_BOTH")
                        cancelled.cancel()
                    } finally { release.complete(Unit) }
                    writer.await()
                    try {
                        cancelled.await()
                        throw AssertionError("QA_HIERARCHY_STOCK_CANCEL_RETURNED")
                    } catch (_: CancellationException) {
                        gate(cancelled.isCancelled, "CANCELLATION_PROPAGATED")
                    }
                    exact(ready(live.await()), listOf(enteringActive), listOf(old, enteringUsed))
                    verifyRaw(expectedAfterWriter, rawWitness(db))
                    exact(ready(reader.observeSelectedStock(chosen, "", 100)), listOf(enteringActive), listOf(old, enteringUsed))
                    verifyRaw(expectedAfterWriter, rawWitness(db))
                }
            }
            val closed = newDb()
            closed.openHelper.writableDatabase
            closed.close()
            gate(CategoryHierarchyReader(closed).observeSelectedStock(valid, "", 100) === HierarchyStockObservation.ReadFailed,
                "CLOSED_REFUSED")
        }
    }

    // QA-only bounded observable typed witness, exact prior mechanism.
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
                                else -> throw AssertionError("QA_HIERARCHY_STOCK_RAW_UNEXPECTED_TYPE")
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
