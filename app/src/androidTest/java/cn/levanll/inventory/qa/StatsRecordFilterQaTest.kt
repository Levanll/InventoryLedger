package cn.levanll.inventory.qa

import android.content.Context
import android.database.Cursor
import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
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
    private lateinit var vm: MainViewModel
    private val listTag = "stats.detail.list"
    private val rice = "QA Rice %_!"
    private val tea = "QA Tea"
    private val all = listOf(205L,204L,208L,207L,203L,202L,206L,201L)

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
    private fun diagnoseFirstRoute(month: YearMonth) {
        val tab = statsTab(false)
        marker("ZH_TAB_LOOKUP")
        compose.onAllNodes(tab).assertCountEquals(1)
        marker("ZH_TAB_UNIQUE")
        compose.onNode(tab).assertIsDisplayed().performClick().assertIsSelected()
        marker("ZH_TAB_SELECTED")

        val label = "${month.label()}全部流水"
        compose.waitUntil(20_000) {
            val state=vm.statsState.value
            state.month==month && !state.loading && !state.overviewLoadFailed
        }
        marker("ZH_OVERVIEW_STATE_READY")
        compose.waitUntil(20_000) { compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().size==1 }
        marker("ZH_OVERVIEW_SCROLL_UNIQUE")
        overviewList().performScrollToNode(hasText(label))
        marker("ZH_OVERVIEW_ALL_SCROLL")
        compose.onAllNodes(hasText(label)).assertCountEquals(1)
        compose.onNodeWithText(label).assertIsDisplayed()
        marker("ZH_OVERVIEW_ALL_VISIBLE")
        compose.onNodeWithText(label).performClick()
        marker("ZH_OVERVIEW_ALL_OPEN_SENT")
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("stats.detail.filterCount").fetchSemanticsNodes().size==1 }
        marker("ZH_DETAIL_COUNT_UNIQUE")
        compose.onNodeWithTag("stats.detail.screen").assertIsDisplayed()
        compose.onAllNodesWithTag(listTag).assertCountEquals(1)
        marker("ZH_DETAIL_LIST_UNIQUE")

        detailList().performScrollToKey("filters")
        marker("ZH_PANEL_KEY_SCROLL")
        compose.onNodeWithTag("stats.detail.filterCount").performScrollTo().assertIsDisplayed()
        marker("ZH_COUNT_VISIBLE")
        compose.onNodeWithTag("stats.detail.filterCount").assertTextEquals("显示 8 / 8 笔流水")
        marker("ZH_COUNT_EXACT")
        val configuration=detailList().fetchSemanticsNode().config
        check(configuration.contains(SemanticsProperties.IndexForKey))
        val index=configuration[SemanticsProperties.IndexForKey]
        marker("ZH_INDEX_MAPPING_PRESENT")
        compose.runOnIdle { check(index("title")==0 && index("filters")==1) }
        marker("ZH_INDEX_HEADER_EXACT")
        for ((position,id) in all.withIndex()) {
            compose.runOnIdle { check(index(id)==position+2) }
            marker("ZH_INDEX_ROW_"+(position+1))
        }
        compose.runOnIdle { check(index("empty")==-1 && index("no_matches")==-1) }
        marker("ZH_INDEX_EMPTY_KEYS_ABSENT")

        detailList().performScrollToKey(205L)
        marker("ZH_UNKNOWN_KEY_SCROLL")
        compose.onAllNodesWithText("FUTURE_TYPE").assertCountEquals(1)
        compose.onNodeWithText("FUTURE_TYPE").assertIsDisplayed()
        marker("ZH_UNKNOWN_TYPE_VISIBLE")
        val note=hasText(" · QA Tea",substring=true)
        compose.onAllNodes(note).assertCountEquals(1)
        compose.onNode(note).assertIsDisplayed()
        marker("ZH_UNKNOWN_NOTE_VISIBLE")
        // Diagnostic ends here: no filter type, text, Apply, Clear or Back.
    }

    @Test fun actualStatsFirstRouteDiagnosticNoWrite() {
        marker("BODY")
        fresh()
        check(InstrumentationRegistry.getArguments().getString("profile")=="240-1")
        val month=YearMonth.now()
        val db=AppDatabase.get(context)
        seed(db,month)
        val seeded=snapshot(db)
        check(seeded.getValue("item").size==2 && seeded.getValue("stock_record").size==8)
        marker("SEED_EXACT")
        lateinit var before: Map<String,String>
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { vm=ViewModelProvider(it)[MainViewModel::class.java]
                val c=it.resources.configuration
                check(c.screenWidthDp==240 && c.fontScale==1f && c.densityDpi==360)
            }
            compose.waitUntil(20_000) { vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable &&
                vm.settings.value.currentVersion=="1.4.1" && vm.inventory.value.allowsRestockAfterExpiry && I18n.lang==Lang.ZH }
            check(snapshot(db)==seeded)
            before=prefs()
            marker("GEOMETRY_BASELINE")
            diagnoseFirstRoute(month)
            check(snapshot(db)==seeded && prefs()==before && YearMonth.now()==month)
            marker("ZH_DIAGNOSTIC_SOURCE_UNCHANGED")
        }
        check(snapshot(db)==seeded && prefs()==before)
        marker("TERMINAL_TYPED_SCHEMA_SEQUENCE_UNCHANGED")
    }
}
