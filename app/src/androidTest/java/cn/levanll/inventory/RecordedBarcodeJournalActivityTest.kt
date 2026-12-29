package cn.levanll.inventory

import android.content.Context
import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.db.SeedData
import cn.levanll.inventory.domain.ItemJournalObservation
import cn.levanll.inventory.domain.ItemJournalReader
import cn.levanll.inventory.domain.JournalBarcode
import cn.levanll.inventory.domain.JournalCurrentItem
import cn.levanll.inventory.domain.JournalKind
import cn.levanll.inventory.domain.JournalNumber
import cn.levanll.inventory.domain.JournalReason
import cn.levanll.inventory.domain.JournalRow
import cn.levanll.inventory.domain.JournalWindow
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Exact original debug synthetic offline QA only: no scanner, lookup,
 * clipboard, provider, edit, stock mutation, export or real data. */
class RecordedBarcodeJournalActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val at = 1760000000000L
    private val version = "synthetic-recorded-barcode-qa"
    private val first = "000aA!%_-:/+?="
    private val second = "000Aa!%_-:/+?="
    private val name = "QA indistinguishable"
    private val spec = "fixture"

    private fun admitted(): Context {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("disposableEmulator") == "true" &&
            args.getString("recordedBarcodeQaOnly") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" &&
            Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName == "cn.levanll.inventory" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        return context
    }
    private fun count(sql: SupportSQLiteDatabase, query: String): Long = sql.query(query).use {
        check(it.moveToFirst() && it.getType(0) == Cursor.FIELD_TYPE_INTEGER)
        it.getLong(0).also { _ -> check(!it.moveToNext()) }
    }
    private fun item(sql: SupportSQLiteDatabase, id: Long, barcode: String?, quantity: Double, deleted: Boolean = false) {
        sql.execSQL("INSERT INTO item (id,name,spec,unit,barcode,category_id,quantity,low_threshold,image_uri,note,expiry_enabled,production_date,shelf_life_days,created_at,updated_at,deleted_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(id, name, spec, "件", barcode, null, quantity, 0.0, null, "QA hidden note", 0,
                null, null, at, at, if(deleted) at else null))
    }
    private fun record(sql: SupportSQLiteDatabase, id: Long, item: Long, kind: String, before: Double, after: Double, reason: String? = null) {
        sql.execSQL("INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(id,item,kind,after-before,before,after,null,reason,"QA hidden history",null,at))
    }
    private fun seedBase(sql: SupportSQLiteDatabase) {
        check(count(sql,"SELECT COUNT(*) FROM item") == 0L && count(sql,"SELECT COUNT(*) FROM stock_record") == 0L)
        item(sql,10101L,first,2.5)
        item(sql,10102L,second,1.25)
        item(sql,10103L,null,1.5)
        item(sql,10104L,"QA code with space",1.75)
        item(sql,10105L,first,0.0)
        item(sql,10106L,"QA removed",3.5,deleted=true)
        record(sql,10201L,10101L,"IN",0.0,3.5)
        record(sql,10202L,10101L,"OUT",3.5,2.5,"MANUAL")
        record(sql,10203L,10102L,"IN",0.0,1.25)
        record(sql,10204L,10103L,"IN",0.0,1.5)
        record(sql,10205L,10104L,"IN",0.0,1.75)
        record(sql,10206L,10105L,"IN",0.0,1.0)
        record(sql,10207L,10105L,"OUT",1.0,0.0)
        record(sql,10208L,10106L,"IN",0.0,3.5)
    }
    private suspend fun schema(db: AppDatabase): List<List<String?>> = db.withTransaction {
        val sql = db.openHelper.readableDatabase
        check(count(sql,"PRAGMA user_version") == 4L)
        sql.query("SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY type,name").use { c ->
            val out = ArrayList<List<String?>>()
            check(c.columnCount == 4)
            while(c.moveToNext()) {
                check(out.size < 256)
                out.add((0..3).map { i -> if(c.isNull(i)) null else {
                    check(c.getType(i) == Cursor.FIELD_TYPE_STRING)
                    c.getString(i).also { check(it.length <= 16384) }
                } })
            }
            out
        }
    }
    private fun prefs(context: Context): Map<String, Map<String, Any?>> {
        val dir = File(File(context.applicationInfo.dataDir).canonicalFile, "shared_prefs")
        if(!dir.exists()) return emptyMap()
        check(dir.isDirectory && dir.canonicalFile == dir.absoluteFile)
        val files = checkNotNull(dir.listFiles())
        check(files.size <= 24)
        return files.sortedBy { it.name }.associate { f ->
            check(f.isFile && f.canonicalFile == f.absoluteFile && f.length() <= 262144 &&
                f.name.matches(Regex("[A-Za-z0-9_.-]+\\.xml")))
            f.name to context.getSharedPreferences(f.name.removeSuffix(".xml"),Context.MODE_PRIVATE).all.mapValues { (_, v) ->
                when(v) {
                    is Boolean, is Int, is Long, is String -> v
                    is Float -> listOf("float",v.toRawBits())
                    is Set<*> -> v.map { check(it is String); it }.toSet()
                    else -> error("unsupported synthetic preference type")
                }
            }
        }
    }
    private data class Witness(val recovery: ByteArray, val schema: List<List<String?>>, val prefs: Map<String,Map<String,Any?>>)
    private fun snapshot(db: AppDatabase, context: Context): Witness = runBlocking(Dispatchers.IO) {
        Witness(RecoveryCapture(db).capture(version,at),schema(db),prefs(context))
    }
    private fun same(expected: Witness, actual: Witness) {
        assertTrue("logical recovery bytes changed",expected.recovery.contentEquals(actual.recovery))
        assertTrue("schema changed",expected.schema == actual.schema)
        assertTrue("typed preferences changed",expected.prefs == actual.prefs)
    }

    @Test fun realJournalShowsExactCurrentCodeAndMissingUnavailableWithoutWrites() {
        val context = admitted()
        check(!context.getDatabasePath("inventory.db").exists())
        val db = AppDatabase.get(context)
        runBlocking(Dispatchers.IO) {
            SeedData.ensureSeeded(db)
            db.withTransaction { seedBase(db.openHelper.writableDatabase) }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { vm = ViewModelProvider(it)[MainViewModel::class.java] }
            compose.waitUntil(15000) {
                val inv = vm.inventory.value
                inv.allowsRestockAfterExpiry && inv.ownsVisibleRows && !inv.loading &&
                    inv.items.map { it.id }.toSet() == setOf(10101L,10102L,10103L,10104L) &&
                    inv.usedUp.map { it.id }.toSet() == setOf(10105L) &&
                    vm.settings.value.consentLoaded && !vm.originalUpdater.state.value.busy && I18n.lang == Lang.ZH
            }
            val before = snapshot(db,context)
            fun tag(value: String) = compose.onNodeWithTag(value)
            val verticalInventory = hasScrollAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
            fun inventoryChild(t: String): SemanticsNodeInteraction {
                compose.onAllNodes(verticalInventory).assertCountEquals(1)
                compose.onNode(verticalInventory).performScrollToNode(hasTestTag(t))
                return tag(t).assertIsDisplayed()
            }
            fun journalChild(t: String): SemanticsNodeInteraction {
                tag("item-journal.list").performScrollToNode(hasTestTag(t))
                return tag(t).assertIsDisplayed()
            }
            fun waitReady(id: Long) {
                compose.waitUntil(15000) { compose.onAllNodesWithTag("item-journal.reread").fetchSemanticsNodes().size == 1 }
                tag("item-journal.reread").assertTextEquals("重新读取")
                journalChild("item-journal.current.id").assertTextEquals("商品 #$id")
                journalChild("item-journal.current.name").assertTextEquals(name)
            }
            fun open(id: Long) {
                inventoryChild("item-journal.open.$id").assertIsEnabled().performClick()
                waitReady(id)
            }
            fun close() {
                tag("item-journal.close").assertIsDisplayed().performClick()
                compose.waitUntil(10000) { compose.onAllNodesWithTag("item-journal.dialog").fetchSemanticsNodes().isEmpty() }
            }
            fun value(value: String) {
                journalChild("item-journal.current.barcode.value").assertTextEquals(value)
                tag("item-journal.current.barcode.missing").assertDoesNotExist()
                tag("item-journal.current.barcode.unavailable").assertDoesNotExist()
                tag("item-journal.list").performScrollToNode(hasText("本机记录，不证明实物条码或唯一归属。"))
                compose.onNodeWithText("本机记录，不证明实物条码或唯一归属。").assertIsDisplayed()
            }
            open(10101L);value(first)
            journalChild("item-journal.record.10202")
            journalChild("item-journal.record.10201")
            tag("item-journal.reread").assertIsDisplayed().performClick()
            waitReady(10101L);value(first);close()
            open(10102L);value(second);close()
            open(10103L)
            journalChild("item-journal.current.barcode.missing").assertTextEquals("未登记")
            tag("item-journal.current.barcode.value").assertDoesNotExist()
            tag("item-journal.current.barcode.unavailable").assertDoesNotExist()
            close()
            open(10104L)
            journalChild("item-journal.current.barcode.unavailable").assertTextEquals("本次无法完整安全展示登记条码。")
            tag("item-journal.current.barcode.value").assertDoesNotExist()
            tag("item-journal.current.barcode.missing").assertDoesNotExist()
            close()
            inventoryChild("used-up.header").performClick()
            open(10105L);value(first) // Same raw code, exact separate retained row; never a uniqueness claim.
            close()
            same(before,snapshot(db,context))
        }
    }

    private fun number(value: Double): JournalNumber = JournalNumber.Real(value.toRawBits())
    private fun row(id: Long, item: Long, kind: JournalKind, before: Double, after: Double, reason: JournalReason = JournalReason.NONE) =
        JournalRow(id,item,at,kind,reason,number(after-before),number(before),number(after),null)
    private fun expected(id: Long, quantity: Double, barcode: JournalBarcode, history: List<JournalRow>) =
        ItemJournalObservation.Ready(JournalCurrentItem(id,name,spec,"件",number(quantity),barcode),JournalWindow(history,false))

    /** Only fixture-owned synthetic malformed SQLite. Preserve storage types,
     * raw barcode bytes (never decoded/logged) and the complete six tables.
     * RecoveryCapture cannot truthfully encode deliberately malformed TEXT/BLOB. */
    private data class Cell(val type: Int, val value: Any?)
    private suspend fun rawWitness(db: AppDatabase): List<List<List<Cell>>> = db.withTransaction {
        val sql = db.openHelper.readableDatabase
        val queries = listOf(
            "SELECT id,name,parent_id,depth,source,icon,sort,created_at FROM category ORDER BY id",
            "SELECT id,name,spec,unit,typeof(barcode),CAST(barcode AS BLOB),category_id,quantity,low_threshold,image_uri,note,expiry_enabled,production_date,shelf_life_days,created_at,updated_at,deleted_at FROM item ORDER BY id",
            "SELECT id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at FROM stock_record ORDER BY id",
            "SELECT id,token,category_id,weight,source,hit_count,updated_at FROM category_rule ORDER BY id",
            "SELECT key,value,updated_at FROM form_memo ORDER BY key",
            "SELECT id,barcode,name,brand,spec,category_id,hit_count,source,updated_at FROM barcode_memo ORDER BY id",
            "SELECT name,seq FROM sqlite_sequence ORDER BY name")
        val widths = listOf(8,17,11,7,3,9,2)
        queries.mapIndexed { index, query ->
            sql.query(query).use { c ->
                check(c.columnCount == widths[index])
                val rows = ArrayList<List<Cell>>()
                while(c.moveToNext()) {
                    check(rows.size < 32)
                    rows.add((0 until c.columnCount).map { i ->
                        val type = c.getType(i)
                        val v = when(type) {
                            Cursor.FIELD_TYPE_NULL -> null
                            Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                            Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i).toRawBits()
                            Cursor.FIELD_TYPE_STRING -> c.getString(i).also { check(it.length <= 4096) }
                            Cursor.FIELD_TYPE_BLOB -> c.getBlob(i).also { check(it.size <= 4096) }.toList()
                            else -> error("unsupported synthetic witness type")
                        }
                        Cell(type,v)
                    })
                }
                rows
            }
        }
    }

    @Test fun actualRoomCurrentBarcodeBoundsAndHistoryRemainReadOnly() = runBlocking(Dispatchers.IO) {
        val context = admitted()
        val beforePrefs = prefs(context)
        suspend fun isolated(block: suspend (AppDatabase) -> Unit) {
            val db = Room.inMemoryDatabaseBuilder(context,AppDatabase::class.java).build()
            try {
                db.openHelper.writableDatabase
                block(db)
            } finally { db.close() }
        }
        isolated { db ->
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                seedBase(sql)
                item(sql,10107L,"x".repeat(256),1.25)
                item(sql,10108L,"x".repeat(257),1.25)
                item(sql,10109L,"",1.25)
                item(sql,10110L,"商品",1.25)
                item(sql,10111L,"a\u007f",1.25)
            }
            val before = RecoveryCapture(db).capture(version,at)
            val beforeSchema = schema(db)
            val reader = ItemJournalReader(db)
            assertTrue("first literal current/history differs",reader.observe(10101L) == expected(10101L,2.5,
                JournalBarcode.Displayable(first),listOf(
                    row(10202L,10101L,JournalKind.OUT,3.5,2.5,JournalReason.MANUAL),
                    row(10201L,10101L,JournalKind.IN,0.0,3.5))))
            assertTrue("second literal current/history differs",reader.observe(10102L) == expected(10102L,1.25,
                JournalBarcode.Displayable(second),listOf(row(10203L,10102L,JournalKind.IN,0.0,1.25))))
            assertTrue("missing literal current/history differs",reader.observe(10103L) == expected(10103L,1.5,
                JournalBarcode.NotRecorded,listOf(row(10204L,10103L,JournalKind.IN,0.0,1.5))))
            assertTrue("unavailable literal current/history differs",reader.observe(10104L) == expected(10104L,1.75,
                JournalBarcode.Unavailable,listOf(row(10205L,10104L,JournalKind.IN,0.0,1.75))))
            assertTrue("retained duplicate literal current/history differs",reader.observe(10105L) == expected(10105L,0.0,
                JournalBarcode.Displayable(first),listOf(
                    row(10207L,10105L,JournalKind.OUT,1.0,0.0),row(10206L,10105L,JournalKind.IN,0.0,1.0))))
            assertSame(ItemJournalObservation.DeletedItem,reader.observe(10106L))
            assertSame(ItemJournalObservation.MissingItem,reader.observe(99999L))
            assertTrue("boundary exact code differs",reader.observe(10107L) == expected(10107L,1.25,
                JournalBarcode.Displayable("x".repeat(256)),emptyList()))
            for(id in 10108L..10111L) assertTrue("non-displayable code changed other fields",
                reader.observe(id) == expected(id,1.25,JournalBarcode.Unavailable,emptyList()))
            assertTrue("valid logical rows changed",before.contentEquals(RecoveryCapture(db).capture(version,at)))
            assertTrue("valid schema changed",beforeSchema == schema(db))
        }
        isolated { db ->
            // Malformed storage is seeded BEFORE any baseline, never via a
            // product write or a real user database. Raw typed witness covers
            // all tables, sequences and schema, not a failed recovery encoding.
            db.withTransaction {
                val sql = db.openHelper.writableDatabase
                item(sql,20101L,null,1.25)
                item(sql,20102L,null,1.5)
                record(sql,20201L,20101L,"IN",0.0,1.25)
                record(sql,20202L,20102L,"IN",0.0,1.5)
                sql.execSQL("UPDATE item SET barcode=X'4142' WHERE id=20101")
                sql.execSQL("UPDATE item SET barcode=CAST(X'80' AS TEXT) WHERE id=20102")
                sql.query("SELECT id,typeof(barcode),CAST(barcode AS BLOB) FROM item ORDER BY id").use { c ->
                    check(c.moveToFirst() && c.getLong(0)==20101L && c.getString(1)=="blob" &&
                        c.getBlob(2).contentEquals(byteArrayOf(65,66)))
                    check(c.moveToNext() && c.getLong(0)==20102L && c.getString(1)=="text" &&
                        c.getBlob(2).contentEquals(byteArrayOf(0x80.toByte())) && !c.moveToNext())
                }
            }
            val before = rawWitness(db)
            val beforeSchema = schema(db)
            val reader = ItemJournalReader(db)
            assertTrue("malformed blob changed other fields",reader.observe(20101L) == expected(20101L,1.25,
                JournalBarcode.Unavailable,listOf(row(20201L,20101L,JournalKind.IN,0.0,1.25))))
            assertTrue("malformed UTF8 changed other fields",reader.observe(20102L) == expected(20102L,1.5,
                JournalBarcode.Unavailable,listOf(row(20202L,20102L,JournalKind.IN,0.0,1.5))))
            assertTrue("malformed raw typed data changed",before == rawWitness(db))
            assertTrue("malformed schema changed",beforeSchema == schema(db))
        }
        assertTrue("typed preferences changed",beforePrefs == prefs(context))
    }
}
