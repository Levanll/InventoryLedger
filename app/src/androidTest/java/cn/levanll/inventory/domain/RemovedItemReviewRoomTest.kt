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
import cn.levanll.inventory.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** Disposable in-memory Room only. No real app database, release, stock operations or raw data output. */
class RemovedItemReviewRoomTest {
    private val at = 1764979200000L
    private val earlier = 1761868800000L

    private fun gate(ok: Boolean, stage: String) {
        if (!ok) throw AssertionError("QA_REMOVED_REVIEW_" + stage)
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

    /** A Main-confined component owner, not an Activity or actual Settings navigation. */
    private class Owner(db: AppDatabase, adapter: (suspend () -> RemovedItemObservation)? = null) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val routes = RemovedSettingsRoutes()
        val route = requireNotNull(routes.openRemoved(routes.page.value as RemovedSettingsPage.Root) { true })
        var allowed = true
        var calls = 0
        private val reader = RemovedItemReader(db)
        val controller = RemovedReviewController(scope, route, { candidate ->
            candidate === route && routes.isCurrent(route) && allowed
        }) {
            calls++
            if (adapter == null) reader.observe() else adapter()
        }
        init { controller.attach(); controller.resume() }
        fun entry() = RemovedReviewEntry(controller.state.value, requireNotNull(controller.currentEpoch()))
        suspend fun awaitList(): RemovedReviewState.ListPage =
            withTimeout(20_000) { controller.state.first { it is RemovedReviewState.ListPage } } as RemovedReviewState.ListPage
        fun dispose() {
            controller.dispose()
            routes.dispose()
            scope.cancel()
        }
    }

    private fun rows(page: RemovedReviewState.ListPage): RemovedItemWindow {
        gate(page.observation is RemovedItemObservation.Ready, "READY_REQUIRED")
        return (page.observation as RemovedItemObservation.Ready).window
    }

    @Test fun actualGlobalPrefixAndBoundedDetailsRemainReadOnly() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                item(db, quantity = 2.0)
                item(db, quantity = 0.0)
                val ids = db.withTransaction { (1..50).map { item(db, at + it) } }
                val name = "A\n".repeat(2048)
                val spec = "\u0000".repeat(4096)
                val target = item(db, at + 51, name, spec)
                val expected = listOf(target) + ids.asReversed().take(49)
                val before = canonical(db)
                withContext(Dispatchers.Main.immediate) {
                    val owner = Owner(db)
                    try {
                        gate(owner.calls == 0 && owner.controller.state.value is RemovedReviewState.Idle, "NO_AUTO_READ")
                        val initial = owner.entry()
                        gate(owner.controller.check(initial), "CHECK_ADMITTED")
                        val first = owner.awaitList()
                        val window = rows(first)
                        gate(window.rows.map { it.id } == expected && window.hasMoreMatchingRowsObserved, "EXACT_GLOBAL_PREFIX")
                        val entry = owner.entry()
                        val canonical = window.rows.first()
                        gate(canonical.name == name && canonical.spec == spec &&
                            ordinaryPreviewAbsent(canonical), "EXACT_RAW_LONG_FIELDS")
                        gate(!owner.controller.viewRow(RemovedReviewRowEntry(entry, canonical.copy())), "NONCANONICAL_ROW_REFUSED")
                        val captured = requireNotNull(removedReviewRowForRendered(entry, canonical))
                        gate(owner.controller.viewRow(captured), "DETAILS_OPEN")
                        val detailsState = owner.controller.state.value as RemovedReviewState.Details
                        gate(detailsState.row === canonical, "EXACT_CANONICAL_DETAIL")
                        val projected = requireNotNull(removedDetailPresentation(detailsState.row))
                        gate(projected.chunks.size == 1024 && !projected.nameEmpty && !projected.specEmpty, "BOUND_DETAILS")
                        for ((field, expectedRaw) in listOf(RemovedDetailField.NAME to name, RemovedDetailField.SPEC to spec)) {
                            val chunks = projected.chunks.filter { it.field == field }
                            val reconstructed = buildString {
                                for (chunk in chunks) for (token in chunk.codePoints.split(" "))
                                    append(String(Character.toChars(token.removePrefix("U+").toInt(16))))
                            }
                            gate(chunks.size == 512 && chunks.all { it.total == 512 && it.codePoints.split(" ").size == 8 } &&
                                reconstructed == expectedRaw, "EXACT_SCALAR_SEQUENCE")
                        }
                        val time = removedTimePresentation(canonical.deletedAtMillis, java.util.TimeZone.getTimeZone("UTC"))
                        gate(time.exactEpochMillis == (at + 51).toString() && time.localWithOffset != null, "EXACT_TIMESTAMP")
                        val oldDetails = owner.entry()
                        gate(!owner.controller.check(oldDetails) && owner.calls == 1 && owner.controller.back(oldDetails), "DETAILS_NO_READ")
                        gate(!owner.controller.viewRow(captured) && !owner.controller.back(oldDetails), "STALE_PAGE_REFUSED")
                        gate(owner.controller.check(owner.entry()), "MANUAL_REFRESH")
                        val refreshed = owner.awaitList()
                        gate(rows(refreshed).rows.map { it.id } == expected && owner.calls == 2, "REFRESH_EXACT")
                        gate(!owner.controller.check(initial), "STALE_IDLE_REFUSED")
                    } finally { owner.dispose() }
                }
                verifyCanonical(before, canonical(db))
            }
        }
    }
    private fun ordinaryPreviewAbsent(row: RemovedItemRow): Boolean = removedOrdinaryPreview(row) == null

    @Test fun actualRealReadDelayedAdapterAndLifecycleOwnership() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                val id = item(db, at)
                val before = canonical(db)
                val reader = RemovedItemReader(db)
                val entered = CompletableDeferred<Job>()
                val release = CompletableDeferred<Unit>()
                val lateReturn = CompletableDeferred<Unit>()
                withContext(Dispatchers.Main.immediate) {
                    var reads = 0
                    val owner = Owner(db) {
                        val observed = reader.observe()
                        if (++reads == 1) {
                            val old = requireNotNull(currentCoroutineContext()[Job])
                            withContext(NonCancellable) {
                                gate(entered.complete(old), "REAL_READ_HELD_ONCE")
                                withTimeout(20_000) { release.await() }
                                gate(lateReturn.complete(Unit), "LATE_ADAPTER_RETURN_BOUNDARY")
                            }
                        }
                        observed
                    }
                    try {
                        val oldIdle = owner.entry()
                        gate(owner.controller.check(oldIdle), "OLD_CHECK")
                        val oldJob = withTimeout(20_000) { entered.await() }
                        val oldLoading = owner.entry()
                        gate(oldLoading.displayed is RemovedReviewState.Loading && oldJob.isActive &&
                            !oldJob.isCompleted && !release.isCompleted, "REAL_READ_CAPTURE_HELD")
                        owner.controller.pause()
                        owner.controller.resume()
                        val fresh = owner.entry()
                        gate(oldIdle.epoch !== fresh.epoch && !owner.controller.isRenderable(oldLoading) &&
                            !owner.controller.check(oldIdle), "OLD_EPOCH_REFUSED")
                        gate(owner.controller.check(fresh), "FRESH_CHECK")
                        val replacement = owner.awaitList()
                        gate(rows(replacement).rows.map { it.id } == listOf(id) && owner.calls == 2, "FRESH_REAL_RESULT")
                        gate(release.complete(Unit), "OLD_ADAPTER_RELEASE_ONCE")
                        withTimeout(20_000) { lateReturn.await(); oldJob.join() }
                        gate(oldJob.isCancelled && owner.controller.state.value === replacement, "NO_LATE_REPLACEMENT")
                        val captured = owner.entry()
                        owner.allowed = false
                        gate(!owner.controller.isRenderable(captured) && !owner.controller.check(captured), "FRESH_PRIORITY_REFUSES")
                        gate(owner.controller.state.value is RemovedReviewState.Idle && owner.calls == 2, "PRIORITY_HIDES_NO_READ")
                        owner.allowed = true
                        gate(!owner.controller.check(captured), "OLD_TERMINAL_REFUSED")
                        gate(owner.routes.close(owner.route), "EXACT_ROUTE_CLOSE")
                        gate(!owner.controller.isRenderable(owner.entry()) && !owner.controller.check(owner.entry()) &&
                            owner.calls == 2, "CLOSED_ROUTE_NO_READ")
                    } finally {
                        release.complete(Unit)
                        owner.dispose()
                    }
                }
                verifyCanonical(before, canonical(db))
            }
        }
    }

    @Test fun actualEmptyUnsupportedAndDeliberateRetryRemainReadOnly() = runBlocking(Dispatchers.IO) {
        withTimeout(90_000) {
            withDb { db ->
                item(db, quantity = 3.0)
                val before = canonical(db)
                withContext(Dispatchers.Main.immediate) {
                    val owner = Owner(db)
                    try {
                        gate(owner.controller.check(owner.entry()), "EMPTY_CHECK")
                        val empty = rows(owner.awaitList())
                        gate(empty.rows.isEmpty() && !empty.hasMoreMatchingRowsObserved, "OBSERVED_EMPTY")
                    } finally { owner.dispose() }
                }
                verifyCanonical(before, canonical(db))
            }
            withDb { db ->
                val id = item(db, at)
                db.withTransaction {
                    val sql = db.openHelper.writableDatabase
                    sql.execSQL("UPDATE main.item SET name=CAST(X'80' AS TEXT) WHERE id=?", arrayOf(id))
                    sql.query("SELECT typeof(name),hex(CAST(name AS BLOB)) FROM main.item WHERE id=?", arrayOf(id)).use { c ->
                        gate(c.moveToFirst() && c.getString(0) == "text" && c.getString(1) == "80" &&
                            !c.moveToNext(), "MALFORMED_ACTUAL_STORAGE")
                    }
                }
                val before = rawWitness(db)
                withContext(Dispatchers.Main.immediate) {
                    val owner = Owner(db)
                    try {
                        gate(owner.controller.check(owner.entry()), "MALFORMED_CHECK")
                        val terminal = owner.awaitList()
                        gate(terminal.observation === RemovedItemObservation.Unsupported, "UNSUPPORTED_NOT_EMPTY")
                        val captured = owner.entry()
                        gate(owner.controller.check(captured), "EXPLICIT_RETRY_ONLY")
                        val retry = owner.awaitList()
                        gate(retry !== terminal && retry.observation === RemovedItemObservation.Unsupported &&
                            owner.calls == 2 && !owner.controller.check(captured), "EXACT_RETRY_REFUSAL")
                    } finally { owner.dispose() }
                }
                verifyRaw(before, rawWitness(db))
            }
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
                                else -> throw AssertionError("QA_REMOVED_REVIEW_RAW_UNEXPECTED_TYPE")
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
