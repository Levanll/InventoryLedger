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

/** Only exact disposable original debug API34 stocktake filter routes. No real inventory,
 * scanner/camera, provider, clipboard, chooser, update action, restore or release. */
class StocktakeUncheckedFilterActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val at = 1760000000000L
    private fun admitted(): Context {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        check(args.getString("disposableEmulator") == "true" &&
            args.getString("stocktakeUncheckedFilterQaOnly") == "true" &&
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
        item(sql, 10101L, "QA duplicate", 10003L, 2.5)
        item(sql, 10102L, "QA duplicate", 10004L, 1.25, "克")
        item(sql, 10103L, "QA zero", 10003L, 0.0)
        item(sql, 10104L, "QA removed", 10004L, 3.0, removed = true)
        record(sql, 10200L, 10103L, "IN", 0.0, 1.0)
        record(sql, 10201L, 10101L, "IN", 0.0, 3.5)
        record(sql, 10202L, 10102L, "IN", 0.0, 1.25)
        record(sql, 10203L, 10103L, "OUT", 1.0, 0.0)
        record(sql, 10204L, 10101L, "OUT", 3.5, 2.5)
        record(sql, 10205L, 10104L, "IN", 0.0, 3.0)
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
        Witness(RecoveryCapture(db).capture("synthetic-stocktake-filter-qa", at), schema(db), prefs(context))
    }
    private fun same(expected: Witness, actual: Witness) {
        assertTrue("logical recovery bytes changed", expected.recovery.contentEquals(actual.recovery))
        assertTrue("schema changed", expected.schema == actual.schema)
        assertTrue("typed preferences changed", expected.prefs == actual.prefs)
    }

    @Test fun realStocktakeUncheckedFilterKeepsReadOnlyScopeAndMarks() {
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
                    inv.items.map { it.id }.toSet() == setOf(10101L,10102L) &&
                    inv.usedUp.map { it.id }.toSet() == setOf(10103L) &&
                    vm.settings.value.consentLoaded && vm.settings.value.updateCheckEnabled != true &&
                    !vm.originalUpdater.state.value.busy && I18n.lang == Lang.ZH
            }
            val primary = snapshot(db, context)
            val canonical = RecoverySnapshotDecoderV1.decode(primary.recovery)
            check(primary.recovery.contentEquals(canonical.encode()))
            check(canonical.items.map { it.id } == (10101L..10104L).toList() &&
                canonical.records.map { it.id } == (10200L..10205L).toList() &&
                canonical.sequences.category == 10004L &&
                canonical.sequences.item == 10104L && canonical.sequences.stockRecord == 10205L &&
                canonical.items.single { it.id == 10104L }.deletedAt == at)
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
            fun phase(lang: Lang, baseline: Witness) {
                check(I18n.lang == lang)
                val zh = lang == Lang.ZH
                fun label(z: String,e: String) = if(zh) z else e
                fun progress(n: Int,total: Int) = if(zh) "已查看 $n / $total 项" else "Reviewed $n / $total items"
                // The list supplies its current full data-key mapping, rather than
                // merely the subset presently composed in the viewport. The source
                // declares exact "row.<id>" keys (not the row's testTag).
                fun keys(vararg visible: Long, allReviewed: Boolean = false) {
                    val expected = visible.toSet()
                    check(expected.size == visible.size && expected.all { it in 10101L..10103L })
                    compose.onAllNodesWithTag("stocktake.screen").assertCountEquals(1)
                    val index = tag("stocktake.screen").fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
                    val (actual, reviewedIndex, emptyIndex) = compose.runOnIdle {
                        Triple((10101L..10104L).associateWith { index("row.$it") }, index("allReviewed"), index("empty"))
                    }
                    assertEquals("True-empty key unexpectedly present in this nonempty fixture", -1, emptyIndex)
                    for ((id, position) in actual) {
                        if (id in expected) assertTrue("Expected row key absent", position >= 0)
                        else assertEquals("Excluded row key present", -1, position)
                    }
                    assertEquals(expected.size, expected.map { actual.getValue(it) }.toSet().size)
                    if (allReviewed) assertTrue("All-reviewed key absent", reviewedIndex >= 0)
                    else assertEquals("All-reviewed key unexpectedly present", -1, reviewedIndex)
                }
                fun idle() {
                    waitTag("stocktake.screen")
                    tag("stocktake.screen").performScrollToNode(hasText(label("尚未读取。","Not read yet.")))
                    compose.onNodeWithText(label("尚未读取。","Not read yet.")).assertIsDisplayed()
                    tag("stocktake.progress").assertDoesNotExist()
                    tag("settings.version").assertDoesNotExist()
                    tag("item-journal.dialog").assertDoesNotExist()
                    tag("item-journal.current.barcode.value").assertDoesNotExist()
                    keys()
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
                fun filter(only: Boolean, remaining: Int) {
                    val action = if (only) label("显示全部","Show all") else label("仅显示未查看","Show unchecked only")
                    val status = if (only) label("当前仅显示未查看 $remaining 项","Showing only $remaining unchecked items")
                        else label("当前范围显示全部商品","Showing all items in this scope")
                    child("stocktake.filter.unchecked").assertTextEquals(action)
                    child("stocktake.filter.status").assertTextEquals(status)
                }
                fun toggle(only: Boolean, remaining: Int) {
                    child("stocktake.filter.unchecked").assertIsEnabled().performClick()
                    filter(only,remaining)
                }
                fun reviewed(n: Int, total: Int) = child("stocktake.progress").assertTextEquals(progress(n,total))
                settingsRoot(); enterStocktake(); read(0,3); filter(false,3); keys(10101L,10102L,10103L)
                row(10101L).assertIsOff().performClick()
                row(10101L).assertIsOn()
                reviewed(1,3); toggle(true,2); reviewed(1,3); keys(10102L,10103L)
                row(10102L).assertIsOff()
                row(10103L).assertIsOff().assertContentDescriptionEquals(label(
                    "QA zero (fixture) (#10103); QA root A / QA leaf (#10003); 账面：0 件; 已用完（保留）",
                    "QA zero (fixture) (#10103); QA root A / QA leaf (#10003); Recorded: 0 pcs; Used up (kept)"))
                tag("stocktake.row.10101").assertDoesNotExist()
                scope("10003",1,2); filter(true,1); keys(10103L); row(10103L).assertIsOff()
                scope("10004",0,1); filter(true,1); keys(10102L); row(10102L).assertIsOff()
                scope("all",1,3); filter(true,2); keys(10102L,10103L)
                row(10102L).performClick(); reviewed(2,3); filter(true,1); keys(10103L)
                row(10103L).performClick(); reviewed(3,3); filter(true,0); keys(allReviewed = true)
                child("stocktake.filter.allReviewed").assertTextEquals(label(
                    "当前范围已全部查看。勾选不代表实物数量正确；显示全部后可取消勾选。",
                    "All items in this scope are reviewed. Checks do not verify physical quantities; show all items to uncheck."))
                tag("stocktake.row.10101").assertDoesNotExist()
                tag("stocktake.row.10102").assertDoesNotExist()
                tag("stocktake.row.10103").assertDoesNotExist()
                toggle(false,3); reviewed(3,3); keys(10101L,10102L,10103L)
                row(10101L).assertIsOn(); row(10102L).assertIsOn(); row(10103L).assertIsOn()
                row(10101L).performClick(); reviewed(2,3); keys(10101L,10102L,10103L); row(10101L).assertIsOff()
                toggle(true,1); keys(10101L); row(10101L).assertIsOff()
                read(2,3); filter(true,1); keys(10101L); row(10101L).assertIsOff()
                toggle(false,3); keys(10101L,10102L,10103L); row(10102L).assertIsOn(); row(10103L).assertIsOn()
                toggle(true,1); keys(10101L)
                same(baseline,snapshot(db,context))
                // Foreground preempt and new visits must reset both filter and marks.
                scenario.moveToState(Lifecycle.State.STARTED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                idle(); read(0,3); filter(false,3); keys(10101L,10102L,10103L)
                row(10101L).assertIsOff(); row(10102L).assertIsOff(); row(10103L).assertIsOff()
                row(10102L).performClick(); toggle(true,2); reviewed(1,3); keys(10101L,10103L)
                leaveStocktake(); same(baseline,snapshot(db,context))
                settingsRoot(); enterStocktake(); read(0,3); filter(false,3); keys(10101L,10102L,10103L)
                row(10101L).assertIsOff(); row(10102L).assertIsOff(); row(10103L).assertIsOff()
                leaveStocktake(); same(baseline,snapshot(db,context))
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
