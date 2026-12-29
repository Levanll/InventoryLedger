package cn.levanll.inventory

import android.content.Context
import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.db.SeedData
import cn.levanll.inventory.domain.HierarchyPathSegment
import cn.levanll.inventory.domain.StocktakeCategory
import cn.levanll.inventory.domain.StocktakeObservation
import cn.levanll.inventory.domain.StocktakeReader
import cn.levanll.inventory.domain.StocktakeRow
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoveryCategoryRow
import cn.levanll.inventory.domain.recovery.RecoveryItemRow
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.domain.recovery.RecoveryStockRecordRow
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Only exact disposable original debug API34. No real inventory, provider,
 * chooser, updater action, backup, release or device data export. */
class StocktakeChecklistActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val at = 1760000000000L
    private val catA = StocktakeCategory(10003L, listOf(HierarchyPathSegment(10001L, "QA root A"), HierarchyPathSegment(10003L, "QA leaf")))
    private val catB = StocktakeCategory(10004L, listOf(HierarchyPathSegment(10002L, "QA root B"), HierarchyPathSegment(10004L, "QA leaf")))
    private val none = StocktakeCategory(null, emptyList())

    private fun admitted(): Context {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("disposableEmulator") == "true" &&
            args.getString("stocktakeQaOnly") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        return context
    }
    private fun category(sql: SupportSQLiteDatabase, id: Long, name: String, parent: Long?, depth: Int, sort: Int) {
        sql.execSQL("INSERT INTO category (id,name,parent_id,depth,source,icon,sort,created_at) VALUES (?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(id, name, parent, depth, "user", null, sort, at))
    }
    private fun item(sql: SupportSQLiteDatabase, id: Long, name: String, cat: Long?, quantity: Double,
                     unit: String = "件", removed: Boolean = false) {
        sql.execSQL("INSERT INTO item (id,name,spec,unit,barcode,category_id,quantity,low_threshold,image_uri,note,expiry_enabled,production_date,shelf_life_days,created_at,updated_at,deleted_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(id, name, "fixture", unit, "QA-BARCODE-$id", cat, quantity, 0.0, null,
                "QA-HIDDEN-NOTE-$id", 0, null, null, at, at, if (removed) at else null))
    }
    private fun record(sql: SupportSQLiteDatabase, id: Long, item: Long, kind: String, before: Double, after: Double) {
        sql.execSQL("INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(id, item, kind, after - before, before, after, null, null, "QA hidden record", null, at))
    }
    private fun count(sql: SupportSQLiteDatabase, query: String): Long = sql.query(query).use {
        check(it.moveToFirst() && it.getType(0) == Cursor.FIELD_TYPE_INTEGER)
        it.getLong(0).also { _ -> check(!it.moveToNext()) }
    }
    private fun seed(sql: SupportSQLiteDatabase) {
        check(count(sql, "SELECT COUNT(*) FROM item") == 0L &&
            count(sql, "SELECT COUNT(*) FROM stock_record") == 0L &&
            count(sql, "SELECT COUNT(*) FROM category WHERE id BETWEEN 10001 AND 10004") == 0L)
        category(sql, 10001L, "QA root A", null, 1, 10000)
        category(sql, 10002L, "QA root B", null, 1, 10001)
        category(sql, 10003L, "QA leaf", 10001L, 2, 1)
        category(sql, 10004L, "QA leaf", 10002L, 2, 1)
        item(sql, 10101L, "QA duplicate", 10003L, 2.5)
        item(sql, 10102L, "QA duplicate", 10004L, 1.25, "克")
        item(sql, 10103L, "QA zero", 10003L, 0.0)
        item(sql, 10104L, "QA uncategorized", null, 1.0, "盒")
        item(sql, 10105L, "QA removed", 10004L, 3.0, removed = true)
        record(sql, 10200L, 10103L, "IN", 0.0, 1.0)
        record(sql, 10201L, 10101L, "IN", 0.0, 2.5)
        record(sql, 10202L, 10102L, "IN", 0.0, 1.25)
        record(sql, 10203L, 10103L, "OUT", 1.0, 0.0)
        record(sql, 10205L, 10105L, "IN", 0.0, 3.0)
    }
    private fun mutate(sql: SupportSQLiteDatabase) {
        // Only this explicitly synthetic writer. The product remains read-only.
        record(sql, 10206L, 10101L, "IN", 2.5, 3.5)
        record(sql, 10207L, 10101L, "OUT", 3.5, 2.5)
        sql.execSQL("UPDATE item SET deleted_at=? WHERE id=10103", arrayOf<Any?>(at))
        sql.execSQL("UPDATE category SET name='QA renamed leaf' WHERE id=10004")
        item(sql, 10106L, "QA new", null, 3.0)
    }
    /** Build the full intended post-writer bytes independently from the exact
     * pre-writer logical snapshot. Never admit arbitrary after-writer data as
     * a new baseline: only the known synthetic category/item/record delta is
     * permitted, with every unrelated row and auto-ID high-water mark pinned. */
    private fun expectedWriterBytes(raw: ByteArray): ByteArray {
        val before = RecoverySnapshotDecoderV1.decode(raw)
        check(raw.contentEquals(before.encode()))
        check(before.createdAt == at &&
            before.sequences.category == 10004L &&
            before.sequences.item == 10105L &&
            before.sequences.stockRecord == 10205L)
        check(before.items.map { it.id } == (10101L..10105L).toList() &&
            before.records.map { it.id } == listOf(10200L, 10201L, 10202L, 10203L, 10205L))
        check(before.categories.single { it.id == 10004L } ==
            RecoveryCategoryRow(10004L, "QA leaf", 10002L, 2, "user", null, 1, at))
        check(before.items.single { it.id == 10103L } ==
            RecoveryItemRow(10103L, "QA zero", "fixture", "件", "QA-BARCODE-10103",
                10003L, 0.0, 0.0, null, "QA-HIDDEN-NOTE-10103", false, null, null, at, at, null))
        check(before.items.single { it.id == 10101L } ==
            RecoveryItemRow(10101L, "QA duplicate", "fixture", "件", "QA-BARCODE-10101",
                10003L, 2.5, 0.0, null, "QA-HIDDEN-NOTE-10101", false, null, null, at, at, null))
        val added = RecoveryItemRow(10106L, "QA new", "fixture", "件", "QA-BARCODE-10106",
            null, 3.0, 0.0, null, "QA-HIDDEN-NOTE-10106", false, null, null, at, at, null)
        val recordUp = RecoveryStockRecordRow(10206L, 10101L, "IN", 1.0, 2.5, 3.5,
            null, null, "QA hidden record", null, at)
        val recordDown = RecoveryStockRecordRow(10207L, 10101L, "OUT", -1.0, 3.5, 2.5,
            null, null, "QA hidden record", null, at)
        return before.copy(
            categories = before.categories.map { if (it.id == 10004L) it.copy(name = "QA renamed leaf") else it },
            items = before.items.map { if (it.id == 10103L) it.copy(deletedAt = at) else it } + added,
            records = before.records + listOf(recordUp, recordDown),
            sequences = before.sequences.copy(item = 10106L, stockRecord = 10207L)
        ).encode()
    }
    private val expected = listOf(
        StocktakeRow(10101L, catA, "QA duplicate", "fixture", "件", 250L, at, at, 10201L),
        StocktakeRow(10103L, catA, "QA zero", "fixture", "件", 0L, at, at, 10203L),
        StocktakeRow(10102L, catB, "QA duplicate", "fixture", "克", 125L, at, at, 10202L),
        StocktakeRow(10104L, none, "QA uncategorized", "fixture", "盒", 100L, at, at, null)
    )
    private fun expectedChanged(): List<StocktakeRow> {
        val renamed = catB.copy(path = listOf(catB.path[0], HierarchyPathSegment(10004L, "QA renamed leaf")))
        return listOf(expected[0].copy(lastRecordId = 10207L), expected[2].copy(category = renamed),
            StocktakeRow(10106L, none, "QA new", "fixture", "件", 300L, at, at, null), expected[3])
    }
    private suspend fun schema(db: AppDatabase): List<List<String?>> = db.withTransaction {
        val sql = db.openHelper.readableDatabase
        check(count(sql, "PRAGMA user_version") == 4L)
        sql.query("SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY type,name").use { c ->
            val out = ArrayList<List<String?>>()
            check(c.columnCount == 4)
            while (c.moveToNext()) {
                check(out.size < 256)
                out.add((0..3).map { i -> if (c.isNull(i)) null else {
                    check(c.getType(i) == Cursor.FIELD_TYPE_STRING)
                    c.getString(i).also { check(it.length <= 16384) }
                } })
            }
            out
        }
    }
    private fun prefs(context: Context): Map<String, Map<String, Any?>> {
        val appDir = java.io.File(context.applicationInfo.dataDir).canonicalFile
        val dir = java.io.File(appDir, "shared_prefs")
        if (!dir.exists()) return emptyMap()
        check(dir.isDirectory && dir.canonicalFile == dir.absoluteFile)
        val files = checkNotNull(dir.listFiles())
        check(files.size <= 24)
        return files.sortedBy { it.name }.associate { f ->
            check(f.isFile && f.canonicalFile == f.absoluteFile && f.length() <= 262144 &&
                f.name.matches(Regex("[A-Za-z0-9_.-]+\\.xml")))
            f.name to context.getSharedPreferences(f.name.removeSuffix(".xml"), Context.MODE_PRIVATE).all.mapValues { (_, v) ->
                when (v) {
                    is Boolean, is Int, is Long, is String -> v
                    is Float -> listOf("float", v.toRawBits())
                    is Set<*> -> v.map { check(it is String); it }.toSet()
                    else -> error("unsupported synthetic preference type")
                }
            }
        }
    }
    private data class Witness(val recovery: ByteArray, val schema: List<List<String?>>, val prefs: Map<String, Map<String, Any?>>)
    private fun snapshot(db: AppDatabase, context: Context): Witness = runBlocking(Dispatchers.IO) {
        Witness(RecoveryCapture(db).capture("synthetic-stocktake-qa", at), schema(db), prefs(context))
    }
    private fun same(expected: Witness, actual: Witness) {
        assertTrue("logical recovery bytes changed", expected.recovery.contentEquals(actual.recovery))
        assertTrue("schema changed", expected.schema == actual.schema)
        assertTrue("typed preferences changed", expected.prefs == actual.prefs)
    }

    @Test fun realSettingsStocktakeReadReviewRefreshAndClosePreservesSyntheticInventory() {
        val context = admitted()
        check(!context.getDatabasePath("inventory.db").exists())
        val db = AppDatabase.get(context)
        runBlocking(Dispatchers.IO) {
            SeedData.ensureSeeded(db)
            db.withTransaction { seed(db.openHelper.writableDatabase) }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            compose.waitUntil(15000) {
                vm.inventory.value.allowsRestockAfterExpiry && vm.inventory.value.ownsVisibleRows &&
                    !vm.inventory.value.loading && vm.inventory.value.items.any { it.id == 10101L } &&
                    vm.settings.value.consentLoaded && !vm.originalUpdater.state.value.busy && I18n.lang == Lang.ZH
            }
            val before = snapshot(db, context)
            fun tag(value: String) = compose.onNodeWithTag(value)
            fun waitTag(value: String) {
                compose.waitUntil(15000) { compose.onAllNodesWithTag(value).fetchSemanticsNodes().size == 1 }
            }
            fun child(value: String): SemanticsNodeInteraction {
                tag("stocktake.screen").performScrollToNode(hasTestTag(value))
                return tag(value).assertExists().assertIsDisplayed()
            }
            fun idle() {
                waitTag("stocktake.screen")
                tag("stocktake.screen").performScrollToNode(hasText("尚未读取。"))
                compose.onNodeWithText("尚未读取。").assertIsDisplayed()
                tag("stocktake.progress").assertDoesNotExist()
            }
            fun read(progress: String) {
                child("stocktake.read").performClick()
                compose.waitUntil(15000) { compose.onAllNodesWithText("重新读取").fetchSemanticsNodes().size == 1 }
                child("stocktake.progress").assertTextEquals(progress)
            }
            fun scope(id: String, progress: String) {
                child("stocktake.choose").performClick()
                child("stocktake.category.$id").performClick()
                child("stocktake.progress").assertTextEquals(progress)
            }
            fun row(id: Long) = child("stocktake.row.$id")
            fun checkRow(id: Long, checked: Boolean) {
                val node = row(id)
                if (checked) node.assertIsOn() else node.assertIsOff()
            }
            fun flip(id: Long, wasChecked: Boolean) {
                checkRow(id, wasChecked)
                row(id).performClick()
                checkRow(id, !wasChecked)
            }
            val stats = hasText("统计") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            compose.onNode(stats).performClick()
            val settings = hasContentDescription("设置") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
            compose.waitUntil(15000) { compose.onAllNodes(settings).fetchSemanticsNodes().size == 1 }
            compose.onNode(settings).performClick()
            tag("settings.stocktake.checklist").performScrollTo().assertIsDisplayed().performClick()
            idle()
            read("已查看 0 / 4 项")
            row(10101L).assertContentDescriptionEquals("QA duplicate (fixture) (#10101); QA root A / QA leaf (#10003); 账面：2.5 件")
            row(10102L).assertContentDescriptionEquals("QA duplicate (fixture) (#10102); QA root B / QA leaf (#10004); 账面：1.25 克")
            row(10103L).assertContentDescriptionEquals("QA zero (fixture) (#10103); QA root A / QA leaf (#10003); 账面：0 件; 已用完（保留）")
            row(10104L).assertContentDescriptionEquals("QA uncategorized (fixture) (#10104); 未分类; 账面：1 盒")
            scope("10003", "已查看 0 / 2 项")
            flip(10101L, false)
            flip(10101L, true)
            flip(10101L, false)
            flip(10103L, false)
            scope("10004", "已查看 0 / 1 项")
            flip(10102L, false)
            scope("all", "已查看 3 / 4 项")
            flip(10104L, false)
            read("已查看 4 / 4 项")
            same(before, snapshot(db, context))
            scope("10004", "已查看 1 / 1 项")
            val expectedAfterWriter = expectedWriterBytes(before.recovery)
            runBlocking(Dispatchers.IO) { db.withTransaction { mutate(db.openHelper.writableDatabase) } }
            val afterWriter = snapshot(db, context)
            assertFalse(before.recovery.contentEquals(expectedAfterWriter))
            assertTrue("synthetic writer delta differs", expectedAfterWriter.contentEquals(afterWriter.recovery))
            assertTrue(before.schema == afterWriter.schema && before.prefs == afterWriter.prefs)
            read("已查看 1 / 4 项")
            checkRow(10101L, false)
            checkRow(10102L, false)
            checkRow(10106L, false)
            checkRow(10104L, true)
            same(afterWriter, snapshot(db, context))
            scenario.moveToState(Lifecycle.State.STARTED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            idle()
            read("已查看 0 / 4 项")
            flip(10104L, false)
            child("stocktake.close").performClick()
            waitTag("settings.stocktake.checklist")
            tag("settings.stocktake.checklist").performScrollTo().performClick()
            idle()
            read("已查看 0 / 4 项")
            child("stocktake.close").performClick()
            waitTag("settings.stocktake.checklist")
            same(afterWriter, snapshot(db, context))
        }
    }

    @Test fun actualRoomStocktakeProjectionAndBoundsFailClosed() = runBlocking(Dispatchers.IO) {
        val context = admitted()
        suspend fun isolated(block: suspend (AppDatabase) -> Unit) {
            val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
            try {
                db.openHelper.writableDatabase
                block(db)
            } finally { db.close() }
        }
        suspend fun stable(db: AppDatabase, obtain: suspend () -> StocktakeObservation): StocktakeObservation {
            val before = RecoveryCapture(db).capture("synthetic-stocktake-reader", at)
            val beforeSchema = schema(db)
            val result = obtain()
            assertTrue("logical recovery bytes changed", before.contentEquals(RecoveryCapture(db).capture("synthetic-stocktake-reader", at)))
            assertTrue("schema changed", beforeSchema == schema(db))
            return result
        }
        isolated { db ->
            db.withTransaction { seed(db.openHelper.writableDatabase) }
            val r = StocktakeReader(db)
            val first = stable(db) { r.observe() } as StocktakeObservation.Ready
            assertTrue("literal initial rows differ", first.snapshot.rows == expected)
            val preWriter = RecoveryCapture(db).capture("synthetic-stocktake-reader", at)
            val preWriterSchema = schema(db)
            val expectedAfterWriter = expectedWriterBytes(preWriter)
            db.withTransaction { mutate(db.openHelper.writableDatabase) }
            val afterWriter = RecoveryCapture(db).capture("synthetic-stocktake-reader", at)
            assertTrue("synthetic reader writer delta differs", expectedAfterWriter.contentEquals(afterWriter))
            assertTrue("reader writer schema changed", preWriterSchema == schema(db))
            val changed = stable(db) { r.observe() } as StocktakeObservation.Ready
            assertTrue("literal changed rows differ", changed.snapshot.rows == expectedChanged())
        }
        isolated { db ->
            val r = StocktakeReader(db)
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                for (i in 1L..500L) item(sql, i, "QA limit", null, 1.0)
                item(sql, 501L, "QA removed limit", null, 1.0, removed = true)
            }
            assertEquals(500, (stable(db) { r.observe() } as StocktakeObservation.Ready).snapshot.rows.size)
            db.withTransaction { item(db.openHelper.writableDatabase, 502L, "QA overflow", null, 1.0) }
            assertSame(StocktakeObservation.TooMany, stable(db) { r.observe() })
        }
        isolated { db ->
            val r = StocktakeReader(db)
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                for (i in 1L..500L) category(sql, i, "QA category $i", null, 1, i.toInt())
            }
            assertTrue((stable(db) { r.observe() } as StocktakeObservation.Ready).snapshot.rows.isEmpty())
            db.withTransaction { category(db.openHelper.writableDatabase, 501L, "QA overflow", null, 1, 501) }
            assertSame(StocktakeObservation.TooMany, stable(db) { r.observe() })
        }
        isolated { db ->
            val r = StocktakeReader(db)
            db.withTransaction { item(db.openHelper.writableDatabase, 1L, "x".repeat(4096), null, 1.0) }
            assertEquals(1, (stable(db) { r.observe() } as StocktakeObservation.Ready).snapshot.rows.size)
            db.withTransaction { db.openHelper.writableDatabase.execSQL("UPDATE item SET name=? WHERE id=1", arrayOf("x".repeat(4097))) }
            assertSame(StocktakeObservation.TooMuchText, stable(db) { r.observe() })
        }
    }
}
