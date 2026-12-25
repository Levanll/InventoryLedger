package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.os.Build
import androidx.room.Room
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
class CategoryHierarchyReaderRoomTest {
    private val at = 1764979200000L
    private val earlier = 1761868800000L

    private fun gate(ok: Boolean, stage: String) {
        if (!ok) throw AssertionError("QA_CATEGORY_HIERARCHY_" + stage)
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

    private suspend fun category(db: AppDatabase, name: String, parent: Long? = null,
                                 depth: Int = 1, sort: Int = 100): Long =
        db.categoryDao().insert(CategoryEntity(name = name, parentId = parent, depth = depth,
            sort = sort, createdAt = earlier))

    private fun ready(result: CategoryHierarchyObservation): CategoryHierarchy {
        gate(result is CategoryHierarchyObservation.Ready, "EXPECTED_READY")
        return (result as CategoryHierarchyObservation.Ready).hierarchy
    }

    private fun selected(graph: CategoryHierarchy, id: Long): HierarchySelection.Ready {
        val result = graph.select(id)
        gate(result is HierarchySelection.Ready, "EXPECTED_SELECTION")
        return result as HierarchySelection.Ready
    }

    private suspend fun canonical(db: AppDatabase): ByteArray =
        RecoveryCapture(db).capture("synthetic-hierarchy", at)

    private fun verifyCanonical(before: ByteArray, after: ByteArray) =
        gate(before.contentEquals(after), "CANONICAL_SIX_TABLES_SEQUENCE_CHANGED")

    @Test fun actualHierarchyIdentitySubtreeAndBoundsRemainReadOnly() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                val reader = CategoryHierarchyReader(db)
                val emptyBefore = canonical(db)
                gate(ready(reader.observe()).rows.isEmpty(), "EMPTY_GRAPH")
                verifyCanonical(emptyBefore, canonical(db))
                val ids = db.withTransaction {
                    val root = category(db, "食品 / A", sort = Int.MIN_VALUE)
                    val other = category(db, "QA-Other", sort = Int.MAX_VALUE)
                    val dry = category(db, "米", root, 2, 7)
                    val sibling = category(db, "QA-Sibling", root, 2, 7)
                    val leaf = category(db, "叶", dry, 3, Int.MAX_VALUE)
                    val zeroOnly = category(db, "QA-Zero", other, 2)
                    val empty = category(db, " QA Empty ", sort = 0)
                    db.itemDao().insert(ItemEntity(name = "QA-Positive", spec = "", unit = "件",
                        categoryId = dry, quantity = 4.0, createdAt = earlier, updatedAt = at))
                    db.itemDao().insert(ItemEntity(name = "QA-Zero", spec = "", unit = "件",
                        categoryId = zeroOnly, quantity = 0.0, createdAt = earlier, updatedAt = at))
                    db.itemDao().insert(ItemEntity(name = "QA-Deleted", spec = "", unit = "件",
                        categoryId = sibling, quantity = 1.0, deletedAt = at, createdAt = earlier, updatedAt = at))
                    listOf(root, other, dry, sibling, leaf, zeroOnly, empty)
                }
                val (root, other, dry, sibling, leaf) = ids
                val zeroOnly = ids[5]; val empty = ids[6]
                val before = canonical(db)
                val graph = ready(reader.observe())
                gate(graph.rows.map { it.category.id } == listOf(root, dry, leaf, sibling, empty, other, zeroOnly),
                    "MANUAL_DFS_ORDER")
                gate(selected(graph, root).descendantIds == listOf(root, dry, leaf, sibling) &&
                    selected(graph, dry).descendantIds == listOf(dry, leaf) &&
                    selected(graph, leaf).descendantIds == listOf(leaf) &&
                    selected(graph, zeroOnly).descendantIds == listOf(zeroOnly) &&
                    selected(graph, empty).descendantIds == listOf(empty) &&
                    graph.select(Long.MAX_VALUE) === HierarchySelection.Unavailable, "EXACT_DESCENDANTS")
                val p = selected(graph, leaf).selected.path
                gate(p.map { it.id } == listOf(root, dry, leaf) &&
                    p.map { it.name } == listOf("食品 / A", "米", "叶") &&
                    selected(graph, empty).selected.category.name == " QA Empty ", "RAW_PATH_IDENTITY")
                gate(ready(reader.observe()).rows == graph.rows, "REPEAT_OBSERVATION")
                verifyCanonical(before, canonical(db))
            }
            // SQLite permits duplicate root labels with NULL parent under its
            // UNIQUE index. Distinct branch labels remain exact IDs, not strings.
            withDb { db ->
                val ids = db.withTransaction {
                    val a = category(db, "QA Same")
                    val b = category(db, "QA Same")
                    val c = category(db, "QA Child", a, 2)
                    val d = category(db, "QA Child", b, 2)
                    listOf(a,b,c,d)
                }
                val before = rawWitness(db)
                val graph = ready(CategoryHierarchyReader(db).observe())
                val a = selected(graph, ids[2]).selected.path
                val b = selected(graph, ids[3]).selected.path
                gate(a.map { it.name } == b.map { it.name } &&
                    a.map { it.id } == listOf(ids[0], ids[2]) &&
                    b.map { it.id } == listOf(ids[1], ids[3]), "DUPLICATE_LABEL_EXACT_IDS")
                verifyRaw(before, rawWitness(db))
            }
            withDb { db ->
                val ids = db.withTransaction { (1..500).map { category(db, "QA-$it") } }
                val reader = CategoryHierarchyReader(db)
                val before = canonical(db)
                gate(ready(reader.observe()).rows.map { it.category.id } == ids, "EXACT_500")
                verifyCanonical(before, canonical(db))
                db.withTransaction {
                    val extra = category(db, "QA-501")
                    db.openHelper.writableDatabase.execSQL("UPDATE category SET name=CAST(X'80' AS TEXT) WHERE id=?", arrayOf(extra))
                }
                val malformedBefore = rawWitness(db)
                gate(reader.observe() === CategoryHierarchyObservation.TooMany, "LOOKAHEAD_BEFORE_NAME_VALIDATION")
                verifyRaw(malformedBefore, rawWitness(db))
            }
        }
    }

    private data class Malformation(val set: String, val expression: String, val type: String)

    @Test fun actualMalformedGraphAndTypedStorageFailClosed() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            val faults = listOf(
                Malformation("id=0", "id", "integer"), Malformation("id=-1", "id", "integer"),
                Malformation("parent_id=0,depth=2", "parent_id", "integer"),
                Malformation("parent_id=-1,depth=2", "parent_id", "integer"),
                Malformation("parent_id=9999,depth=2", "parent_id", "integer"),
                Malformation("parent_id=id,depth=2", "parent_id", "integer"),
                Malformation("depth=2", "depth", "integer"), Malformation("depth=4", "depth", "integer"),
                Malformation("depth=1.5", "depth", "real"), Malformation("depth='QA-invalid'", "depth", "text"),
                Malformation("sort=1.25", "sort", "real"), Malformation("sort=2147483648", "sort", "integer"),
                Malformation("parent_id=1.5,depth=2", "parent_id", "real"),
                Malformation("name=CAST(X'80' AS TEXT)", "name", "text"),
                Malformation("name=CAST(X'410042' AS TEXT)", "name", "text"),
                Malformation("name=X'6162'", "name", "blob"),
                Malformation("name=''", "name", "text"), Malformation("name='   '", "name", "text"),
                Malformation("name=printf('%.*c',4097, 'x')", "name", "text")
            )
            faults.forEach { fault ->
                withDb { db ->
                    db.withTransaction {
                        category(db, "QA-Good")
                        val id = category(db, "QA-Bad")
                        val sql = db.openHelper.writableDatabase
                        sql.execSQL("UPDATE category SET ${fault.set} WHERE id=?", arrayOf(id))
                        val actualId = when (fault.set) { "id=0" -> 0L; "id=-1" -> -1L; else -> id }
                        sql.query("SELECT typeof(${fault.expression}) FROM category WHERE id=?", arrayOf(actualId)).use { c ->
                            gate(c.moveToFirst() && c.getString(0) == fault.type && !c.moveToNext(), "MALFORMED_RAW_TYPE")
                        }
                        if (fault.set.contains("4097")) sql.query("SELECT length(CAST(name AS BLOB)) FROM category WHERE id=?", arrayOf(actualId)).use { c ->
                            gate(c.moveToFirst() && c.getType(0) == Cursor.FIELD_TYPE_INTEGER && c.getLong(0) == 4097L && !c.moveToNext(), "MALFORMED_EXACT_OVERSIZE")
                        }
                    }
                    val before = rawWitness(db)
                    gate(CategoryHierarchyReader(db).observe() === CategoryHierarchyObservation.Unsupported,
                        "MALFORMED_GRAPH_NOT_PARTIAL")
                    verifyRaw(before, rawWitness(db))
                }
            }
            // Disconnected 2-node cycle with valid other root is never hidden
            // as an empty or partial successful tree.
            withDb { db ->
                db.withTransaction {
                    category(db, "QA-Valid")
                    val a = category(db, "QA-A")
                    val b = category(db, "QA-B")
                    val sql = db.openHelper.writableDatabase
                    sql.execSQL("UPDATE category SET parent_id=?,depth=2 WHERE id=?", arrayOf(b,a))
                    sql.execSQL("UPDATE category SET parent_id=?,depth=3 WHERE id=?", arrayOf(a,b))
                }
                val before = rawWitness(db)
                gate(CategoryHierarchyReader(db).observe() === CategoryHierarchyObservation.Unsupported, "DISCONNECTED_CYCLE")
                verifyRaw(before, rawWitness(db))
            }
            withDb { db ->
                db.withTransaction {
                    val root = category(db, "QA-Root")
                    category(db, "QA-Gap", root, 3)
                }
                val before = rawWitness(db)
                gate(CategoryHierarchyReader(db).observe() === CategoryHierarchyObservation.Unsupported, "DEPTH_GAP")
                verifyRaw(before, rawWitness(db))
            }
        }
    }

    @Test fun actualAggregateAndLookaheadReadOnly() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                val exact = "界".repeat(1365) + "x"
                gate(exact.toByteArray(Charsets.UTF_8).size == 4096, "EXACT_NAME_BYTES")
                val id = category(db, exact)
                val before = canonical(db)
                gate(selected(ready(CategoryHierarchyReader(db).observe()), id).selected.category.name == exact,
                    "EXACT_UTF8_BOUND")
                verifyCanonical(before, canonical(db))
            }
            withDb { db ->
                // Equal names under NULL parent are legitimate distinct IDs.
                val text = "x".repeat(4096)
                val ids = db.withTransaction { (1..256).map { category(db, text) } }
                val before = rawWitness(db)
                val graph = ready(CategoryHierarchyReader(db).observe())
                gate(graph.rows.map { it.category.id } == ids && graph.rows.all { it.category.name == text },
                    "EXACT_AGGREGATE_BOUND")
                verifyRaw(before, rawWitness(db))
                category(db, "x")
                val over = rawWitness(db)
                gate(CategoryHierarchyReader(db).observe() === CategoryHierarchyObservation.TooMuchText, "AGGREGATE_NOT_EMPTY")
                verifyRaw(over, rawWitness(db))
            }
        }
    }

    @Test fun actualNestedReadFailureAndQueuedCancellation() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            val unopened = newDb()
            try {
                gate(!unopened.isOpen && CategoryHierarchyReader(unopened).observe() === CategoryHierarchyObservation.ReadFailed,
                    "UNOPENED_READ_FAILED")
                gate(!unopened.isOpen, "UNOPENED_REMAINS_UNOPENED")
            } finally { unopened.close() }
            withDb { db ->
                val row = category(db, "QA-Category")
                val reader = CategoryHierarchyReader(db)
                val before = canonical(db)
                db.withTransaction {
                    gate(reader.observe() === CategoryHierarchyObservation.ReadFailed, "NESTED_REFUSED")
                    gate(withContext(Dispatchers.Default) { reader.observe() } === CategoryHierarchyObservation.ReadFailed,
                        "INHERITED_NESTED_REFUSED")
                }
                coroutineScope {
                    val held = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    val holder = async { db.withTransaction { held.complete(Unit); release.await() } }
                    held.await()
                    val live = async(start = CoroutineStart.UNDISPATCHED) { reader.observe() }
                    val cancelled = async(start = CoroutineStart.UNDISPATCHED) { reader.observe() }
                    try {
                        gate(!live.isCompleted && !cancelled.isCompleted, "HELD_TRANSACTION_BLOCKS_BOTH")
                        cancelled.cancel()
                    } finally { release.complete(Unit) }
                    holder.await()
                    try {
                        cancelled.await()
                        throw AssertionError("QA_CATEGORY_HIERARCHY_CANCEL_RETURNED")
                    } catch (_: CancellationException) {
                        gate(cancelled.isCancelled, "CANCELLATION_PROPAGATED")
                    }
                    gate(ready(live.await()).rows.map { it.category.id } == listOf(row), "LIVE_AFTER_HELD_TRANSACTION")
                }
                verifyCanonical(before, canonical(db))
            }
            val closed = newDb()
            closed.openHelper.writableDatabase
            closed.close()
            gate(CategoryHierarchyReader(closed).observe() === CategoryHierarchyObservation.ReadFailed, "CLOSED_READ_FAILED")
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
                                else -> throw AssertionError("QA_CATEGORY_HIERARCHY_RAW_UNEXPECTED_TYPE")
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
