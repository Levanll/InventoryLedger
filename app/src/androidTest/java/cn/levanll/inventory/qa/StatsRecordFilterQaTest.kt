package cn.levanll.inventory.qa

import android.content.Context
import android.database.Cursor
import android.os.Build
import android.view.WindowInsets
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import cn.levanll.inventory.MainActivity
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.domain.YearMonth
import cn.levanll.inventory.domain.PhysicalCountAudit
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Actual MainActivity read-only QA on a fresh disposable, owned API34 fixture only. */
class StatsRecordFilterQaTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = inst.targetContext
    private val device get() = UiDevice.getInstance(inst)
    private lateinit var vm: MainViewModel
    private val listTag = "stats.detail.list"
    private val rice = "QA Rice %_!"
    private val tea = "QA Tea"
    private val all = listOf(205L,204L,208L,207L,203L,202L,206L,201L)
    private val aRows = listOf(201L,202L,203L,204L,205L)
    private val bRows = listOf(206L,207L,208L)

    private fun marker(value: String) {
        inst.sendStatus(2, android.os.Bundle().apply { putString("qa_stats_marker", value) })
    }

    private fun exactDevice(ctx: Context, pkg: String): Boolean =
        Build.VERSION.SDK_INT == 34 && Build.TYPE == "userdebug" &&
            Build.HARDWARE == "ranchu" && Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            ctx.packageName == pkg && (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun prefs(): Map<String,String> {
        val root = File(context.applicationInfo.dataDir).canonicalFile
        val folder = File(root, "shared_prefs")
        if (!folder.exists()) return emptyMap()
        check(folder.canonicalFile.parentFile == root && folder.isDirectory)
        return checkNotNull(folder.listFiles()).associate { f ->
            check(f.name in setOf("i18n.xml", "update_check.xml") &&
                f.canonicalFile.parentFile == folder.canonicalFile && f.isFile && f.length() <= 65536)
            f.name to MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        }
    }

    private fun fresh() {
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true")
        check(exactDevice(context, "cn.levanll.inventory.next"))
        check(exactDevice(inst.context, "cn.levanll.inventory.next.test"))
        val db = context.getDatabasePath("inventory.db")
        check(listOf("", "-wal", "-shm", "-journal").none { File(db.path + it).exists() })
        check(prefs().isEmpty())
        marker("FRESH_OWNED")
    }

    private data class Cell(val type: Int, val value: Any?)
    private fun snapshot(db: AppDatabase): Map<String, List<List<Cell>>> = runBlocking {
        db.withTransaction {
            val sql = db.openHelper.readableDatabase
            check(sql.inTransaction())
            fun rows(query: String): List<List<Cell>> = sql.query(query).use { c ->
                buildList {
                    while (c.moveToNext()) add((0 until c.columnCount).map { i ->
                        val type = c.getType(i)
                        Cell(type, when (type) {
                            Cursor.FIELD_TYPE_NULL -> null
                            Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                            Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i).toRawBits()
                            Cursor.FIELD_TYPE_STRING -> c.getString(i)
                            else -> error("qa_unexpected_storage_type")
                        })
                    })
                }
            }
            check(rows("PRAGMA user_version") == listOf(listOf(Cell(Cursor.FIELD_TYPE_INTEGER,4L))))
            check(rows("PRAGMA integrity_check") == listOf(listOf(Cell(Cursor.FIELD_TYPE_STRING,"ok"))))
            check(rows("PRAGMA foreign_key_check").isEmpty())
            val result = linkedMapOf<String,List<List<Cell>>>()
            for (table in listOf("category","item","stock_record","category_rule","form_memo","barcode_memo")) {
                val order = if (table == "form_memo") "[key] COLLATE BINARY" else "id"
                result[table] = rows("SELECT * FROM $table ORDER BY $order")
                check(result.getValue(table).isNotEmpty())
                result["schema_$table"] = rows("PRAGMA table_info($table)")
                result["fk_$table"] = rows("PRAGMA foreign_key_list($table)")
                result["idx_$table"] = rows("PRAGMA index_list($table)")
            }
            result["schema"] = rows("SELECT type,name,tbl_name,sql FROM sqlite_schema ORDER BY type,name,tbl_name")
            result["sequence"] = rows("SELECT name,seq FROM sqlite_sequence ORDER BY name COLLATE BINARY")
            result["room"] = rows("SELECT id,identity_hash FROM room_master_table ORDER BY id")
            result["locale"] = rows("SELECT locale FROM android_metadata ORDER BY locale")
            result
        }
    }

    // Exact known synthetic history; no claim that this exercises Undo generation.
    private fun seed(db: AppDatabase, month: YearMonth) = runBlocking {
        db.withTransaction {
            val sql = db.openHelper.writableDatabase
            val t = month.startMillis() + 12L * 60 * 60 * 1000
            check(t + 10_000 < month.endMillis())
            sql.execSQL("INSERT INTO category (id,name,parent_id,depth,source,icon,sort,created_at) VALUES (?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(31L,"QA category",null,1,"user",null,100,t))
            fun item(id: Long, name: String, quantity: Double) {
                sql.execSQL("INSERT INTO item (id,name,spec,unit,barcode,category_id,quantity,low_threshold,image_uri,note,expiry_enabled,production_date,shelf_life_days,created_at,updated_at,deleted_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(id,name,"","件",null,31L,quantity,0.0,null,null,0,null,null,t,t,null))
            }
            item(101L,rice,6.0); item(102L,tea,4.0)
            fun record(id: Long, item: Long, type: String, delta: Double, before: Double, after: Double,
                       time: Long, reason: String? = null, note: String? = null, reverted: Long? = null) {
                check(before + delta == after)
                sql.execSQL("INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(id,item,type,delta,before,after,null,reason,note,reverted,t+time))
            }
            record(201L,101L,"IN",5.0,0.0,5.0,1000L,note="QA-R201")
            record(202L,101L,"OUT",-2.0,5.0,3.0,2000L,note="QA-R202",reverted=203L)
            record(203L,101L,"IN",2.0,3.0,5.0,2000L,reason="REVERT",note="QA-R203")
            check(PhysicalCountAudit.REASON=="COUNT" && PhysicalCountAudit.NOTE=="Physical count correction")
            record(204L,101L,"ADJUST",1.0,5.0,6.0,5000L,reason=PhysicalCountAudit.REASON,note=PhysicalCountAudit.NOTE)
            record(205L,101L,"FUTURE_TYPE",0.0,6.0,6.0,6000L,note="QA Tea")
            record(206L,102L,"IN",4.0,0.0,4.0,1000L,note="QA-R206")
            record(207L,102L,"IN",1.0,4.0,5.0,3000L,note="QA-R207",reverted=208L)
            record(208L,102L,"OUT",-1.0,5.0,4.0,4000L,reason="REVERT",note="QA-R208")
            sql.execSQL("INSERT INTO category_rule (id,token,category_id,weight,source,hit_count,updated_at) VALUES (?,?,?,?,?,?,?)",
                arrayOf<Any?>(41L,"qa",31L,1.0,"learned",1,t))
            sql.execSQL("INSERT INTO form_memo ([key],value,updated_at) VALUES (?,?,?)",
                arrayOf<Any?>("seed_version","2",t))
            sql.execSQL("INSERT INTO barcode_memo (id,barcode,name,brand,spec,category_id,hit_count,source,updated_at) VALUES (?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(51L,"QA0001",rice,null,null,31L,1,"local",t))
        }
    }

    private fun statsTab(english: Boolean) = hasText(if (english) "Stats" else "统计") and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun overviewList() = compose.onNode(hasScrollAction())
    private fun detailList() = compose.onNodeWithTag(listTag)
    private fun reach(tag: String): SemanticsNodeInteraction {
        detailList().performScrollToKey("filters")
        return compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
    }

    private fun openAll(month: YearMonth, english: Boolean) {
        val label = if (english) "All records in ${month.label()}" else "${month.label()}全部流水"
        compose.waitUntil(20_000) {
            val state=vm.statsState.value
            state.month==month && !state.loading && !state.overviewLoadFailed &&
                compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().size==1
        }
        overviewList().performScrollToNode(hasText(label))
        compose.onNodeWithText(label).assertIsDisplayed().performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("stats.detail.filterCount").fetchSemanticsNodes().size == 1 }
    }

    private fun openItem(name: String) {
        compose.waitUntil(20_000) {
            val state=vm.statsState.value
            !state.loading && !state.overviewLoadFailed &&
                state.rows.count { it.itemName==name }==1 &&
                compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().size==1
        }
        overviewList().performScrollToNode(hasText(name))
        compose.onNodeWithText(name).assertIsDisplayed().performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("stats.detail.filterCount").fetchSemanticsNodes().size == 1 }
    }

    private fun count(expected: List<Long>, total: Int, english: Boolean) {
        val label = if (english) "Showing ${expected.size} of $total records"
                    else "显示 ${expected.size} / $total 笔流水"
        reach("stats.detail.filterCount").assertTextEquals(label)
        val config = detailList().fetchSemanticsNode().config
        val index = config[SemanticsProperties.IndexForKey]
        compose.runOnIdle {
            check(index("title") == 0 && index("filters") == 1)
            for (id in all) {
                val expectedIndex = expected.indexOf(id)
                check(index(id) == if (expectedIndex < 0) -1 else expectedIndex + 2)
            }
            check(index("empty") == if (total == 0) 2 else -1)
            check(index("no_matches") == if (total > 0 && expected.isEmpty()) 2 else -1)
        }
    }

    private data class Geometry(val full: Rect, val clipped: Rect)
    private fun geometry(node: SemanticsNode): Geometry {
        val pos = node.positionInRoot
        val full = Rect(pos.x,pos.y,pos.x+node.size.width,pos.y+node.size.height)
        return Geometry(full,node.boundsInRoot)
    }
    private fun contains(outer: Rect, inner: Rect): Boolean =
        inner.left >= outer.left-1f && inner.top >= outer.top-1f &&
            inner.right <= outer.right+1f && inner.bottom <= outer.bottom+1f
    private fun whole(g: Geometry) = contains(g.full,g.clipped) && contains(g.clipped,g.full)
    private fun action(tag: String, label: String, diagnostic: String? = null): SemanticsNodeInteraction {
        fun step(suffix: String) { diagnostic?.let { marker(it+"_"+suffix) } }
        step("BEGIN")
        val a = reach(tag).assertIsEnabled().assertHasClickAction()
        step("REACHED")
        val g = geometry(a.fetchSemanticsNode())
        check(whole(g) && g.clipped.width >= 108f && g.clipped.height >= 108f)
        step("BOUNDS")
        val match = hasText(label) and hasAnyAncestor(hasTestTag(tag))
        compose.onAllNodes(match,useUnmergedTree=true).assertCountEquals(1)
        step("LABEL_UNIQUE")
        val child = compose.onNode(match,useUnmergedTree=true).assertIsDisplayed().assertTextEquals(label)
        step("LABEL_VISIBLE")
        val layouts = mutableListOf<TextLayoutResult>()
        child.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { f -> check(f(layouts)) }
        check(layouts.size==1 && layouts.single().layoutInput.text.text==label &&
            layouts.single().lineCount > 0 && !layouts.single().hasVisualOverflow &&
            (0 until layouts.single().lineCount).none { layouts.single().isLineEllipsized(it) })
        step("LABEL_LAYOUT")
        val cg = geometry(child.fetchSemanticsNode())
        check(whole(cg) && contains(g.clipped,cg.full) &&
            kotlin.math.abs(cg.full.width-layouts.single().size.width)<=1f &&
            kotlin.math.abs(cg.full.height-layouts.single().size.height)<=1f)
        step("LABEL_FULL")
        return a
    }

    private fun select(type: String, english: Boolean, diagnostic: String? = null) {
        val text = when(type) {
            "all" -> if (english) "All" else "全部"
            "inbound" -> if (english) "Inbound" else "入库"
            "outbound" -> if (english) "Outbound" else "出库"
            "adjustment" -> if (english) "Adjustments" else "调整"
            else -> error("qa_type")
        }
        val tag = "stats.detail.filterType.$type"
        action(tag,text,diagnostic).performClick()
        diagnostic?.let { marker(it+"_CLICK_SENT") }
        reach(tag).assertIsSelected()
        diagnostic?.let { marker(it+"_SELECTED") }
    }

    private fun imeVisible(scenario: ActivityScenario<MainActivity>): Boolean {
        var visible = false
        scenario.onActivity {
            visible = it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        }
        return visible
    }

    private fun query(scenario: ActivityScenario<MainActivity>, value: String, diagnostic: String? = null) {
        fun step(suffix: String) { diagnostic?.let { marker(it+"_"+suffix) } }
        step("BEGIN")
        val field = reach("stats.detail.filterName").assertIsEnabled()
        val g=geometry(field.fetchSemanticsNode())
        check(whole(g) && g.clipped.width>=108f && g.clipped.height>=108f)
        step("REACHED_BOUNDS")
        field.performClick()
        step("CLICK_SENT")
        compose.waitUntil(10_000) { imeVisible(scenario) }
        check(device.currentPackageName == context.packageName)
        field.assertIsFocused()
        step("FOCUS_IME")
        field.assertIsFocused().performTextReplacement(value)
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(value)))
        step("VALUE_EXACT")
        check(imeVisible(scenario) && device.currentPackageName == context.packageName)
        compose.onNodeWithTag("stats.detail.screen").assertIsDisplayed()
        field.assertIsFocused()
        step("BACK_READY")
        check(device.pressBack())
        step("BACK_SENT")
        compose.waitUntil(10_000) { !imeVisible(scenario) }
        compose.onNodeWithTag("stats.detail.screen").assertIsDisplayed()
        reach("stats.detail.filterPending").assertIsDisplayed()
        step("DISMISSED_PENDING")
    }

    private fun apply(english: Boolean) = action("stats.detail.filterApply",if(english) "Apply name filter" else "应用名称筛选").performClick()
    private fun clear(english: Boolean) = action("stats.detail.filterClear",if(english) "Clear filters" else "清除筛选").performClick()
    private fun back() = compose.onNodeWithTag("stats.detail.back").assertIsDisplayed().performClick()

    private fun case(scenario: ActivityScenario<MainActivity>, month: YearMonth, english: Boolean) {
        val phase=if(english) "EN" else "ZH"
        openAll(month,english);count(all,8,english)
        detailList().performScrollToKey(205L)
        compose.onNodeWithText("FUTURE_TYPE").assertIsDisplayed()
        compose.onNode(hasText(" · QA Tea",substring=true)).assertIsDisplayed()
        marker(phase+"_FIRST_ROUTE_UNKNOWN")
        select("outbound",english,phase+"_FIRST_OUTBOUND");count(listOf(208L,202L),8,english)
        marker(phase+"_FIRST_OUTBOUND_ORDER")
        detailList().performScrollToKey(202L)
        marker(phase+"_REVERT_KEY_SCROLL")
        val reversalTime = month.startMillis() + 12L * 60 * 60 * 1000 + 2000L
        val reversalPattern = if (english) "MMM d, HH:mm" else "M月d日 HH:mm"
        val reversalLocale = if (english) java.util.Locale.ENGLISH else java.util.Locale.SIMPLIFIED_CHINESE
        val reversalNote = java.text.SimpleDateFormat(reversalPattern, reversalLocale)
            .format(java.util.Date(reversalTime)) + " · QA-R202"
        val noteMatch = hasText(reversalNote,substring=false,ignoreCase=false) and hasAnyAncestor(hasTestTag(listTag))
        compose.onAllNodes(noteMatch,useUnmergedTree=true).assertCountEquals(1)
        marker(phase+"_REVERT_NOTE_UNIQUE")
        compose.onNode(noteMatch,useUnmergedTree=true).assertIsDisplayed().assertTextEquals(reversalNote)
        marker(phase+"_REVERT_NOTE_VISIBLE")
        val reversalBadge = if (english) "  Reverted" else "  已撤销"
        val badgeMatch = hasText(reversalBadge,substring=false,ignoreCase=false) and hasAnyAncestor(hasTestTag(listTag))
        compose.onAllNodes(badgeMatch,useUnmergedTree=true).assertCountEquals(1)
        marker(phase+"_REVERT_BADGE_UNIQUE")
        compose.onNode(badgeMatch,useUnmergedTree=true).assertIsDisplayed().assertTextEquals(reversalBadge)
        marker(phase+"_REVERT_VISIBLE")
        select("inbound",english);count(listOf(207L,203L,206L,201L),8,english)
        marker(phase+"_INBOUND_ORDER")
        select("adjustment",english);count(listOf(204L),8,english)
        detailList().performScrollToKey(204L)
        compose.onNodeWithText(if(english) "Count correction" else "实盘调整").assertIsDisplayed()
        marker(phase+"_ADJUSTMENT_ORDER")
        select("all",english);count(all,8,english)
        marker(phase+"_TYPE_ORDER")
        query(scenario,"%_!",phase+"_FIRST_QUERY");count(all,8,english)
        marker(phase+"_NAME_PENDING_ALL");apply(english)
        count(listOf(205L,204L,203L,202L,201L),8,english)
        marker(phase+"_NAME_LITERAL_ORDER")
        select("outbound",english);count(listOf(202L),8,english)
        marker(phase+"_NAME_TYPE_COMBINED")
        query(scenario,"Tea");count(listOf(202L),8,english);apply(english);count(listOf(208L),8,english)
        marker(phase+"_NAME_TEA_OUT")
        select("all",english);count(listOf(208L,207L,206L),8,english)
        marker(phase+"_NAME_TEA_ALL")
        // All + Tea excludes unknown row 205 whose note (not name) is QA Tea.
        query(scenario,"");count(listOf(208L,207L,206L),8,english)
        marker(phase+"_NAME_BLANK_PENDING")
        apply(english);count(all,8,english)
        marker(phase+"_NAME_BLANK_APPLIED")
        query(scenario,"Absent");apply(english);count(emptyList(),8,english)
        detailList().performScrollToKey("no_matches")
        compose.onNodeWithTag("stats.detail.noMatches").assertIsDisplayed()
        marker(phase+"_NAME_NO_MATCH")
        clear(english);count(all,8,english)
        marker(phase+"_NAME_CLEARED")
        query(scenario,"rIcE");apply(english);count(listOf(205L,204L,203L,202L,201L),8,english)
        marker(phase+"_NAME_CASE_INSENSITIVE")
        // Leave the filtered state and verify the next exact request defaults.
        back()
        marker(phase+"_SEARCH_APPLY_CLEAR_IME")
        openItem(rice);count(aRows,5,english)
        compose.onNodeWithTag("stats.detail.filterName").assertDoesNotExist()
        marker(phase+"_ITEM_A_DEFAULT")
        select("outbound",english);count(listOf(202L),5,english)
        marker(phase+"_ITEM_A_OUT")
        back();openItem(tea);count(bRows,3,english)
        compose.onNodeWithTag("stats.detail.filterName").assertDoesNotExist()
        marker(phase+"_ITEM_B_DEFAULT")
        select("adjustment",english);count(emptyList(),3,english)
        marker(phase+"_ITEM_B_NO_MATCH")
        back();openAll(month,english);count(all,8,english)
        marker(phase+"_WHOLE_REENTRY")
        back()
        compose.onNodeWithContentDescription(if(english) "Previous month" else "上月").assertIsDisplayed().performClick()
        openAll(month.prev(),english);count(emptyList(),0,english)
        detailList().performScrollToKey("empty")
        compose.onNodeWithTag("stats.detail.empty").assertIsDisplayed()
        marker(phase+"_TRUE_EMPTY")
        back()
        compose.onNodeWithContentDescription(if(english) "Next month" else "下月").assertIsDisplayed().performClick()
        openAll(month,english);count(all,8,english);back()
        marker(phase+"_NEXT_REENTRY")
        marker(phase+"_ITEM_REENTRY_TRUE_EMPTY")
    }

    @Test fun actualStatsRecordFiltersBilingualNoWrite() {
        marker("BODY")
        fresh()
        val profile=InstrumentationRegistry.getArguments().getString("profile")
        val expectedWidth=when(profile) {"240-1"->240;"320-2"->320;"400-1"->400;else->error("qa_profile")}
        val expectedFont=if(profile=="320-2") 2f else 1f
        val month=YearMonth.now()
        val db=AppDatabase.get(context)
        seed(db,month)
        val seeded=snapshot(db)
        check(seeded.getValue("item").size==2 && seeded.getValue("stock_record").size==8)
        marker("SEED_EXACT")
        lateinit var expectedTerminalPrefs: Map<String,String>
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { vm=ViewModelProvider(it)[MainViewModel::class.java]
                val c=it.resources.configuration
                check(c.screenWidthDp==expectedWidth && c.fontScale==expectedFont && c.densityDpi==360)
            }
            compose.waitUntil(20_000) { vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable &&
                vm.settings.value.currentVersion=="1.4.1" && vm.inventory.value.allowsRestockAfterExpiry && I18n.lang==Lang.ZH }
            check(snapshot(db)==seeded)
            val zhPrefs=prefs()
            marker("GEOMETRY_BASELINE")
            compose.onNode(statsTab(false)).performClick().assertIsSelected()
            case(scenario,month,false)
            check(snapshot(db)==seeded && prefs()==zhPrefs)
            marker("ZH_SOURCE_UNCHANGED")
            compose.onNodeWithText("EN").assertIsDisplayed().performClick()
            compose.waitUntil(10_000) { I18n.lang==Lang.EN &&
                runCatching { prefs()["i18n.xml"] }.getOrNull()?.let { it!=zhPrefs["i18n.xml"] }==true }
            val enPrefs=prefs()
            expectedTerminalPrefs=enPrefs
            check(enPrefs.filterKeys { it!="i18n.xml" }==zhPrefs.filterKeys { it!="i18n.xml" })
            marker("LANGUAGE_SWITCH")
            case(scenario,month,true)
            check(snapshot(db)==seeded && prefs()==enPrefs && YearMonth.now()==month)
            marker("EN_SOURCE_UNCHANGED")
        }
        check(snapshot(db)==seeded && prefs()==expectedTerminalPrefs)
        marker("TERMINAL_TYPED_SCHEMA_SEQUENCE_UNCHANGED")
    }
}
