package cn.levanll.inventory.domain

import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteException
import android.os.Build
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** Private synthetic DAO/service acceptance; no Activity, real database, or external source. */
class UsedUpCountRoomTest {
    private fun withRoom(block: suspend (AppDatabase, InventoryService) -> Unit) {
        val args = InstrumentationRegistry.getArguments()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(args.getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName == "cn.levanll.inventory.next" &&
            instrumentation.context.packageName == "cn.levanll.inventory.next.test" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            "disposable_debug_api34_required"
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            runBlocking(Dispatchers.IO) { block(db, InventoryService(db)) }
        } finally {
            db.close()
        }
    }

    private fun row(
        id: Long, name: String = "item", spec: String = "", barcode: String? = null,
        category: Long? = null, qty: Double = 0.0, deleted: Boolean = false
    ) = ItemEntity(id = id, name = name, spec = spec, barcode = barcode,
        categoryId = category, quantity = qty, createdAt = 1L, updatedAt = 1L,
        deletedAt = if (deleted) 2L else null)

    private suspend fun seed(db: AppDatabase) = db.withTransaction {
        val cat = db.categoryDao()
        check(cat.insert(CategoryEntity(id = 101L, name = "rootA", createdAt = 1L)) == 101L)
        check(cat.insert(CategoryEntity(id = 102L, name = "childA", parentId = 101L, depth = 2, createdAt = 1L)) == 102L)
        check(cat.insert(CategoryEntity(id = 103L, name = "rootB", createdAt = 1L)) == 103L)
        check(cat.insert(CategoryEntity(id = 104L, name = "emptyC", createdAt = 1L)) == 104L)
        val rows = listOf(
            row(1, name = "alpha%", category = 101),
            row(2, name = "beta", spec = "_", category = 102, qty = -1.0),
            row(3, name = "bang!", category = 102),
            row(4, name = "gamma", barcode = "00123", category = 102),
            row(5, name = "delta", barcode = "00123", category = 103, qty = -2.0),
            row(6, name = "epsilon", barcode = "123"),
            row(7, name = "zeta", barcode = "AbC", category = 101),
            row(8, name = "eta", barcode = "abc", category = 103),
            row(9, name = "theta", barcode = " 00123 "),
            row(10, name = "iota", barcode = "00123", category = 102, qty = 1.0),
            row(11, name = "kappa", barcode = "00123", category = 102, deleted = true),
            row(12, name = "lambda", barcode = " "),
            row(13, name = "with space")
        )
        for (item in rows) check(db.itemDao().insert(item) == item.id)
    }

    private suspend fun capture(db: AppDatabase): ByteArray =
        RecoveryCapture(db).capture("synthetic-used-up-count", 1L)

    private suspend fun unchanged(db: AppDatabase, before: ByteArray) {
        check(before.contentEquals(capture(db))) { "synthetic_six_table_sequence_changed" }
    }

    private suspend fun parity(
        db: AppDatabase, service: InventoryService, keyword: String, category: Long?,
        expected: Set<Long>, expectedCategoryIds: List<Long>
    ) {
        // Explicit expected IDs are independent of the old list and new count.
        val previous = service.listUsedUp(keyword, category)
        check(previous.size == expected.size && previous.map { it.id }.toSet() == expected) {
            "synthetic_old_projection_membership"
        }
        val fromService: Long = service.countUsedUp(keyword, category)
        val fromDao: Long = db.itemDao().countUsedUp(
            escapeStockSearchLiteral(keyword), keyword.takeUnless { it.isBlank() },
            if (category == null) 0 else 1, expectedCategoryIds
        )
        check(fromService == expected.size.toLong() && fromDao == expected.size.toLong()) {
            "synthetic_count_membership"
        }
    }

    @Test
    fun countMatchesIndependentStoredRowOracleAcrossLegacyScopes() = withRoom { db, service ->
        seed(db)
        val before = capture(db)
        parity(db, service, "", null, setOf(1,2,3,4,5,6,7,8,9,12,13), listOf(-1))
        parity(db, service, "", 101, setOf(1,2,3,4,7), listOf(101,102))
        parity(db, service, "", 102, setOf(2,3,4), listOf(102))
        parity(db, service, "", 103, setOf(5,8), listOf(103))
        parity(db, service, "", 104, emptySet(), listOf(104))
        // The legacy descendant CTE includes its requested root even if absent.
        parity(db, service, "", 999, emptySet(), listOf(999))
        check(db.itemDao().countUsedUp("", null, 1, listOf(-1L)) == 0L)
        unchanged(db, before)
    }

    @Test
    fun countPreservesLiteralKeywordAndExactRawBarcode() = withRoom { db, service ->
        seed(db)
        val before = capture(db)
        val cases: List<Pair<String, Set<Long>>> = listOf(
            "%" to setOf(1L), "_" to setOf(2L), "!" to setOf(3L),
            "00123" to setOf(4L,5L), "123" to setOf(6L),
            "AbC" to setOf(7L), "abc" to setOf(8L), " 00123 " to setOf(9L),
            " " to setOf(13L), "0012" to emptySet(), "absent" to emptySet(),
            "ALPHA%" to setOf(1L)
        )
        for ((keyword, expected) in cases) parity(db, service, keyword, null, expected, listOf(-1))
        parity(db, service, "00123", 101, setOf(4L), listOf(101,102))
        parity(db, service, "00123", 103, setOf(5), listOf(103))
        // Distinct raw null bind, not empty-keyword behavior.
        check(db.itemDao().countUsedUp("00123", null, 0, listOf(-1L)) == 0L)
        unchanged(db, before)
    }

    @Test
    fun countLargeStoredSetWithoutMaterializingList() = withRoom { db, service ->
        suspend fun add(first: Long, last: Long) = db.withTransaction {
            for (id in first..last) {
                check(db.itemDao().insert(row(id, name = "bulk", qty = if (id % 2L == 0L) -1.0 else 0.0)) == id)
            }
        }
        db.withTransaction {
            check(db.itemDao().insert(row(10001, name = "bulk", qty = 1.0)) == 10001L)
            check(db.itemDao().insert(row(10002, name = "bulk", deleted = true)) == 10002L)
        }
        add(1L, 1001L)
        var before = capture(db)
        check(service.countUsedUp("", null) == 1001L && service.countUsedUp("bulk", null) == 1001L)
        check(db.itemDao().countUsedUp("", null, 0, listOf(-1L)) == 1001L)
        unchanged(db, before)
        add(1002L, 10000L)
        before = capture(db)
        check(service.countUsedUp("", null) == 10000L && service.countUsedUp("bulk", null) == 10000L)
        check(db.itemDao().countUsedUp("", null, 0, listOf(-1L)) == 10000L)
        check(service.countUsedUp("absent", null) == 0L)
        unchanged(db, before)
    }

    private class QueuedDispatcher : CoroutineDispatcher() {
        val queue = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block) }
        fun drain() {
            repeat(16) {
                val next = queue.pollFirst() ?: return
                next.run()
            }
            check(queue.isEmpty()) { "synthetic_dispatch_bound" }
        }
    }

    // A private non-copyable identity marker: coroutine stack recovery cannot clone an Any-token constructor.
    private class RollbackMarker(val token: Any) : RuntimeException()

    private fun hasTable(sql: SupportSQLiteDatabase, name: String): Boolean =
        sql.query("SELECT COUNT(*) FROM main.sqlite_master WHERE type = 'table' AND name = ?", arrayOf(name)).use {
            check(it.moveToFirst())
            val count = it.getLong(0)
            check(count == 0L || count == 1L)
            check(!it.moveToNext())
            count == 1L
        }

    private fun noTempShadows(sql: SupportSQLiteDatabase): Boolean =
        sql.query("SELECT COUNT(*) FROM temp.sqlite_master WHERE name IN ('item', 'qa_count_item_shadow')").use {
            check(it.moveToFirst())
            val count = it.getLong(0)
            check(!it.moveToNext())
            count == 0L
        }

    private suspend fun schema(db: AppDatabase): List<List<String?>> = db.withTransaction {
        val sql = db.openHelper.readableDatabase
        check(sql.inTransaction())
        sql.query("SELECT type, name, tbl_name, sql FROM main.sqlite_master ORDER BY type COLLATE BINARY, name COLLATE BINARY, tbl_name COLLATE BINARY").use { cursor ->
            val rows = ArrayList<List<String?>>()
            while (cursor.moveToNext()) {
                check(rows.size < 128) { "synthetic_schema_bound" }
                rows.add((0..3).map { if (cursor.isNull(it)) null else cursor.getString(it) })
            }
            rows
        }
    }

    private suspend fun expectSqlFailure(block: suspend () -> Unit) {
        try {
            block()
            error("synthetic_sql_unexpected_success")
        } catch (_: SQLiteException) {
            currentCoroutineContext().ensureActive()
        }
    }

    @Test
    fun countReadFailureAndCanceledCallerNeverReturnZero() = withRoom { db, service ->
        // Separate disposable database: the temporary DDL below is never committed.
        db.itemDao().insert(row(1, name = "fault-control"))
        val before = capture(db)
        val schemaBefore = schema(db)
        check(service.countUsedUp("", null) == 1L)
        check(db.itemDao().countUsedUp("", null, 0, listOf(-1L)) == 1L)
        val dispatcher = QueuedDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var calls = 0
        try {
            val result = scope.async { calls += 1; service.countUsedUp("", null) }
            check(dispatcher.queue.size == 1 && !result.isCompleted && calls == 0)
            result.cancel()
            dispatcher.drain()
            try {
                result.await()
                error("synthetic_canceled_count_returned")
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
            }
            check(result.isCancelled && calls == 0)
        } finally {
            scope.cancel()
            dispatcher.drain()
        }
        unchanged(db, before)

        val token = Any()
        val marker = RollbackMarker(token)
        var markerObserved = false
        try {
            try {
                db.withTransaction<Unit> {
                    val sql = db.openHelper.writableDatabase
                    check(db.isOpen && sql.inTransaction())
                    check(hasTable(sql, "item") && !hasTable(sql, "qa_count_item_shadow") && noTempShadows(sql))
                    sql.execSQL("ALTER TABLE main.item RENAME TO qa_count_item_shadow")
                    check(!hasTable(sql, "item") && hasTable(sql, "qa_count_item_shadow") && noTempShadows(sql))
                    expectSqlFailure {
                        sql.query("SELECT COUNT(*) FROM main.item WHERE deleted_at IS NULL AND quantity <= 0").use {
                            check(it.moveToFirst())
                            it.getLong(0)
                        }
                    }
                    expectSqlFailure { db.itemDao().countUsedUp("", null, 0, listOf(-1L)) }
                    expectSqlFailure { service.countUsedUp("", null) }
                    check(sql.inTransaction() && !hasTable(sql, "item") && hasTable(sql, "qa_count_item_shadow") && noTempShadows(sql))
                    throw marker
                }
            } catch (e: RollbackMarker) {
                check(e === marker && e.token === token) { "synthetic_rollback_marker_identity" }
                markerObserved = true
            }
            check(markerObserved) { "synthetic_rollback_marker_not_observed" }
        } finally {
            check(schemaBefore == schema(db)) { "synthetic_schema_rollback_changed" }
            db.withTransaction {
                val sql = db.openHelper.readableDatabase
                check(hasTable(sql, "item") && !hasTable(sql, "qa_count_item_shadow") && noTempShadows(sql))
            }
            unchanged(db, before)
            check(service.countUsedUp("", null) == 1L)
            check(db.itemDao().countUsedUp("", null, 0, listOf(-1L)) == 1L)
        }
    }
}
