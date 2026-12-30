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
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.db.SeedData
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Only exact disposable original debug API34 combined routes. No real inventory,
 * scanner/camera, provider, clipboard, chooser, update action, restore or release. */
class StocktakeBarcodeCombinedActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val at = 1760000000000L
    private val firstCode = "000aA!%_-:/+?="
    private val peerCode = "000Aa!%_-:/+?="
    private val longCode = "x".repeat(256)
    private fun admitted(): Context {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("disposableEmulator") == "true" &&
            args.getString("stocktakeBarcodeCombinedQaOnly") == "true" &&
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
                     unit: String = "件", barcode: String? = null, removed: Boolean = false) {
        sql.execSQL("INSERT INTO item (id,name,spec,unit,barcode,category_id,quantity,low_threshold,image_uri,note,expiry_enabled,production_date,shelf_life_days,created_at,updated_at,deleted_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(id, name, "fixture", unit, barcode, cat, quantity, 0.0, null,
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
        item(sql, 10101L, "QA duplicate", 10003L, 2.5, barcode = firstCode)
        item(sql, 10102L, "QA duplicate", 10004L, 1.25, "克", barcode = peerCode)
        item(sql, 10103L, "QA zero", 10003L, 0.0, barcode = firstCode)
        item(sql, 10104L, "QA uncategorized", null, 1.0, "盒")
        item(sql, 10105L, "QA removed", 10004L, 3.0, barcode = "QA-NEVER-DISPLAY-REMOVED", removed = true)
        item(sql, 10106L, "QA unavailable", 10004L, 1.75, barcode = "QA code with space")
        item(sql, 10107L, "QA long", null, 1.25, barcode = longCode)
        record(sql, 10200L, 10103L, "IN", 0.0, 1.0)
        record(sql, 10201L, 10101L, "IN", 0.0, 3.5)
        record(sql, 10202L, 10102L, "IN", 0.0, 1.25)
        record(sql, 10203L, 10103L, "OUT", 1.0, 0.0)
        record(sql, 10204L, 10101L, "OUT", 3.5, 2.5)
        record(sql, 10205L, 10105L, "IN", 0.0, 3.0)
        record(sql, 10206L, 10106L, "IN", 0.0, 1.75)
        record(sql, 10207L, 10107L, "IN", 0.0, 1.25)
    }
    private suspend fun schema(db: AppDatabase): List<List<String?>> = db.withTransaction {
        val sql = db.openHelper.readableDatabase
        check(count(sql, "PRAGMA user_version") == 4L)
        sql.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) }
        sql.query("PRAGMA integrity_check(1)").use { c ->
            check(c.moveToFirst() && c.getType(0) == Cursor.FIELD_TYPE_STRING &&
                c.getString(0) == "ok" && !c.moveToNext())
        }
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
        Witness(RecoveryCapture(db).capture("synthetic-combined-route-qa", at), schema(db), prefs(context))
    }
    private fun same(expected: Witness, actual: Witness) {
        assertTrue("logical recovery bytes changed", expected.recovery.contentEquals(actual.recovery))
        assertTrue("schema changed", expected.schema == actual.schema)
        assertTrue("typed preferences changed", expected.prefs == actual.prefs)
    }

    @Test fun realStocktakeJournalRoundTripKeepsStockHistoryAndCurrentCode() {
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
                val inv = vm.inventory.value
                inv.allowsRestockAfterExpiry && inv.ownsVisibleRows && !inv.loading &&
                    inv.items.map { it.id }.toSet() == setOf(10101L,10102L,10104L,10106L,10107L) &&
                    inv.usedUp.map { it.id }.toSet() == setOf(10103L) &&
                    vm.settings.value.consentLoaded && vm.settings.value.updateCheckEnabled != true &&
                    !vm.originalUpdater.state.value.busy && I18n.lang == Lang.ZH
            }
            val primary = snapshot(db, context)
            val canonical = RecoverySnapshotDecoderV1.decode(primary.recovery)
            check(primary.recovery.contentEquals(canonical.encode()))
            check(canonical.items.map { it.id } == (10101L..10107L).toList() &&
                canonical.records.map { it.id } == (10200L..10207L).toList() &&
                canonical.sequences.category == 10004L &&
                canonical.sequences.item == 10107L && canonical.sequences.stockRecord == 10207L)
            check(canonical.items.single { it.id == 10101L }.barcode == firstCode &&
                canonical.items.single { it.id == 10102L }.barcode == peerCode &&
                canonical.items.single { it.id == 10103L }.barcode == firstCode &&
                canonical.items.single { it.id == 10104L }.barcode == null &&
                canonical.items.single { it.id == 10105L }.deletedAt == at &&
                canonical.items.single { it.id == 10106L }.barcode == "QA code with space" &&
                canonical.items.single { it.id == 10107L }.barcode == longCode)
            fun tag(value: String) = compose.onNodeWithTag(value)
            fun waitTag(value: String) = compose.waitUntil(15000) {
                compose.onAllNodesWithTag(value).fetchSemanticsNodes().size == 1
            }
            fun waitGone(value: String) = compose.waitUntil(10000) {
                compose.onAllNodesWithTag(value).fetchSemanticsNodes().isEmpty()
            }
            fun button(text: String) = hasContentDescription(text) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
            fun tab(text: String) = hasText(text) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            fun child(value: String): SemanticsNodeInteraction {
                tag("stocktake.screen").performScrollToNode(hasTestTag(value))
                return tag(value).assertExists().assertIsDisplayed()
            }
            val verticalInventory = hasScrollAction() and
                SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
            fun inventoryChild(t: String): SemanticsNodeInteraction {
                compose.onAllNodes(verticalInventory).assertCountEquals(1)
                compose.onNode(verticalInventory).performScrollToNode(hasTestTag(t))
                return tag(t).assertIsDisplayed()
            }
            fun journalChild(t: String): SemanticsNodeInteraction {
                tag("item-journal.list").performScrollToNode(hasTestTag(t))
                return tag(t).assertIsDisplayed()
            }
            fun phase(lang: Lang, baseline: Witness) {
                check(I18n.lang == lang)
                val zh = lang == Lang.ZH
                fun label(z: String,e: String) = if(zh) z else e
                fun progress(n: Int,total: Int) = if(zh) "已查看 $n / $total 项" else "Reviewed $n / $total items"
                fun idle() {
                    waitTag("stocktake.screen")
                    tag("stocktake.screen").performScrollToNode(hasText(label("尚未读取。","Not read yet.")))
                    compose.onNodeWithText(label("尚未读取。","Not read yet.")).assertIsDisplayed()
                    tag("stocktake.progress").assertDoesNotExist()
                    tag("settings.version").assertDoesNotExist()
                    tag("item-journal.dialog").assertDoesNotExist()
                    tag("item-journal.current.barcode.value").assertDoesNotExist()
                }
                fun read(n: Int,total: Int) {
                    child("stocktake.read").performClick()
                    compose.waitUntil(15000) {
                        compose.onAllNodesWithText(label("重新读取","Read again")).fetchSemanticsNodes().size == 1
                    }
                    child("stocktake.progress").assertTextEquals(progress(n,total))
                }
                fun scope(id: String,n: Int,total: Int) {
                    child("stocktake.choose").performClick()
                    child("stocktake.category.$id").performClick()
                    child("stocktake.progress").assertTextEquals(progress(n,total))
                }
                fun settingsRoot() {
                    compose.onNode(tab(label("统计","Stats"))).performClick()
                    val settings = button(label("设置","Settings"))
                    compose.waitUntil(15000) { compose.onAllNodes(settings).fetchSemanticsNodes().size == 1 }
                    compose.onNode(settings).performClick()
                    waitTag("settings.stocktake.checklist")
                    tag("settings.version").assertExists()
                }
                fun enterStocktake() {
                    tag("settings.stocktake.checklist").performScrollTo().assertIsDisplayed().performClick()
                    idle()
                }
                fun leaveStocktake() {
                    child("stocktake.close").performClick()
                    waitTag("settings.stocktake.checklist")
                    tag("settings.version").assertExists()
                    tag("stocktake.screen").assertDoesNotExist()
                    compose.onNodeWithContentDescription(label("返回","Back")).assertIsDisplayed().performClick()
                    compose.onNode(tab(label("库存","Inventory"))).performClick()
                    compose.waitUntil(15000) {
                        vm.inventory.value.ownsVisibleRows && !vm.inventory.value.loading &&
                            vm.inventory.value.items.any { it.id == 10101L }
                    }
                    tag("settings.version").assertDoesNotExist()
                }
                fun row(id: Long)=child("stocktake.row.$id")
                fun checkOff(id:Long)=row(id).assertIsOff()
                fun waitReady(id: Long,name:String) {
                    waitTag("item-journal.reread")
                    tag("item-journal.reread").assertTextEquals(label("重新读取","Read again"))
                    journalChild("item-journal.current.id").assertTextEquals(label("商品 #$id","Item #$id"))
                    journalChild("item-journal.current.name").assertTextEquals(name)
                    tag("stocktake.screen").assertDoesNotExist()
                    tag("settings.version").assertDoesNotExist()
                }
                fun open(id:Long,name:String) {
                    inventoryChild("item-journal.open.$id").assertIsEnabled().performClick()
                    waitReady(id,name)
                }
                fun closeJournal() {
                    tag("item-journal.close").assertIsDisplayed().performClick()
                    waitGone("item-journal.dialog")
                    tag("item-journal.current.barcode.value").assertDoesNotExist()
                }
                fun value(expected:String) {
                    journalChild("item-journal.current.barcode.value").assertTextEquals(expected)
                    tag("item-journal.current.barcode.missing").assertDoesNotExist()
                    tag("item-journal.current.barcode.unavailable").assertDoesNotExist()
                    val caveat=label("本机记录，不证明实物条码或唯一归属。",
                        "Local record only; not proof of the physical barcode or unique ownership.")
                    tag("item-journal.list").performScrollToNode(hasText(caveat))
                    compose.onNodeWithText(caveat).assertIsDisplayed()
                }
                settingsRoot(); enterStocktake(); read(0,6)
                row(10101L).assertContentDescriptionEquals(label(
                    "QA duplicate (fixture) (#10101); QA root A / QA leaf (#10003); 账面：2.5 件",
                    "QA duplicate (fixture) (#10101); QA root A / QA leaf (#10003); Recorded: 2.5 pcs"))
                row(10102L).assertContentDescriptionEquals(label(
                    "QA duplicate (fixture) (#10102); QA root B / QA leaf (#10004); 账面：1.25 克",
                    "QA duplicate (fixture) (#10102); QA root B / QA leaf (#10004); Recorded: 1.25 g"))
                row(10103L).assertContentDescriptionEquals(label(
                    "QA zero (fixture) (#10103); QA root A / QA leaf (#10003); 账面：0 件; 已用完（保留）",
                    "QA zero (fixture) (#10103); QA root A / QA leaf (#10003); Recorded: 0 pcs; Used up (kept)"))
                row(10104L).assertContentDescriptionEquals(label(
                    "QA uncategorized (fixture) (#10104); 未分类; 账面：1 盒",
                    "QA uncategorized (fixture) (#10104); Uncategorized; Recorded: 1 box"))
                row(10106L).assertExists(); row(10107L).assertExists()
                tag("stocktake.row.10105").assertDoesNotExist()
                scope("10003",0,2); checkOff(10101L); row(10101L).performClick(); row(10101L).assertIsOn()
                checkOff(10103L)
                scope("10004",0,2); checkOff(10102L)
                scope("none",0,2); checkOff(10104L)
                scope("all",1,6)
                same(baseline,snapshot(db,context))
                // Actual observed foreground loss clears the transient checklist.
                scenario.moveToState(Lifecycle.State.STARTED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                idle();read(0,6);checkOff(10101L);row(10101L).performClick()
                child("stocktake.progress").assertTextEquals(progress(1,6))
                same(baseline,snapshot(db,context))
                leaveStocktake()
                same(baseline,snapshot(db,context))
                open(10101L,"QA duplicate");value(firstCode)
                journalChild("item-journal.record.10204")
                journalChild("item-journal.record.10201")
                tag("item-journal.reread").assertIsDisplayed().performClick()
                waitReady(10101L,"QA duplicate");value(firstCode);closeJournal()
                same(baseline,snapshot(db,context))
                open(10102L,"QA duplicate");value(peerCode);closeJournal()
                open(10104L,"QA uncategorized")
                journalChild("item-journal.current.barcode.missing").assertTextEquals(label("未登记","Not recorded"))
                tag("item-journal.current.barcode.value").assertDoesNotExist()
                tag("item-journal.current.barcode.unavailable").assertDoesNotExist()
                closeJournal()
                open(10106L,"QA unavailable")
                journalChild("item-journal.current.barcode.unavailable").assertTextEquals(label(
                    "本次无法完整安全展示登记条码。","The recorded barcode cannot be fully displayed safely in this read."))
                tag("item-journal.current.barcode.value").assertDoesNotExist()
                tag("item-journal.current.barcode.missing").assertDoesNotExist()
                closeJournal()
                open(10107L,"QA long");value(longCode);closeJournal()
                if (!vm.inventory.value.usedUpExpanded) inventoryChild("used-up.header").performClick()
                open(10103L,"QA zero");value(firstCode);closeJournal()
                same(baseline,snapshot(db,context))
                settingsRoot();enterStocktake();read(0,6);checkOff(10101L)
                tag("item-journal.dialog").assertDoesNotExist()
                row(10102L).assertIsOff()
                leaveStocktake()
                same(baseline,snapshot(db,context))
            }
            phase(Lang.ZH,primary)
            // Explicit language preference is the only intentional post-baseline
            // data change; all inventory and other typed preferences must match.
            compose.onNodeWithText("EN").assertIsDisplayed().performClick()
            val pref=java.io.File(context.applicationInfo.dataDir,"shared_prefs/i18n.xml")
            compose.waitUntil(15000) {
                I18n.lang == Lang.EN && pref.isFile &&
                   !java.io.File(pref.parentFile,"i18n.xml.bak").exists() &&
                   context.getSharedPreferences("i18n", Context.MODE_PRIVATE).getString("lang",null)=="en"
            }
            val enPrefs=primary.prefs.toMutableMap().apply {
                this["i18n.xml"]=primary.prefs["i18n.xml"].orEmpty()+("lang" to "en")
            }
            val english=primary.copy(prefs=enPrefs)
            same(english,snapshot(db,context))
            phase(Lang.EN,english)
            same(english,snapshot(db,context))
        }
    }
}
