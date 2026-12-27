package cn.levanll.inventory.qa

import android.content.Context
import android.database.Cursor
import android.os.Build
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.MainActivity
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.LaunchExpiryDecision
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Actual MainActivity read-only QA on a fresh disposable, owned API34 fixture only. */
class RestockStatusFilterQaTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = inst.targetContext
    private lateinit var vm: MainViewModel
    private val listTag = "restock.list"
    private val allIds = (101L..107L).toList()
    private val day = 86_400_000L

    private fun marker(value: String) {
        inst.sendStatus(2, android.os.Bundle().apply { putString("qa_restock_marker", value) })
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

    private data class SeedRow(val id: Long, val quantity: Double, val threshold: Double,
        val unit: String, val deleted: Boolean = false)
    // Fixed synthetic input plus separately declared expected ordered UI rows.
    private val seeds = listOf(
        SeedRow(101L,0.0,2.0,"件"), SeedRow(102L,1.25,3.5,"克"),
        SeedRow(103L,2.0,2.0,"毫升"), SeedRow(104L,0.0,1.0,"瓶"),
        SeedRow(105L,4.0,2.0,"件"), SeedRow(106L,0.0,0.0,"件"),
        SeedRow(107L,0.0,5.0,"件",deleted=true)
    )
    private data class Fixture(val profile: String, val rows: List<Long>, val itemIds: List<Long>) {
        fun forBand(band: String): List<Long> = when (band) {
            "all" -> rows
            "depleted" -> rows.filter { it == 101L || it == 104L }
            "below" -> rows.filter { it == 102L }
            "at_threshold" -> rows.filter { it == 103L }
            else -> error("qa_band")
        }
    }
    private fun fixture(profile: String): Fixture = when(profile) {
        "240-1" -> Fixture(profile,listOf(101L,102L,103L,104L),allIds)
        "320-2" -> Fixture(profile,listOf(101L,102L,104L),allIds.filter { it != 103L })
        "400-1" -> Fixture(profile,emptyList(),listOf(105L,106L,107L))
        else -> error("qa_profile")
    }

    // Only the previously verified fresh synthetic DB is seeded. Expiry is
    // untracked for every row. A retained/deleted zero has real IN and OUT
    // history in the synthetic fixture; no UI stock action occurs.
    private fun seed(db: AppDatabase, fixture: Fixture, now: Long) = runBlocking {
        db.withTransaction {
            val sql = db.openHelper.writableDatabase
            sql.execSQL("INSERT INTO category (id,name,parent_id,depth,source,icon,sort,created_at) VALUES (?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(31L,"QA restock category",null,1,"user",null,100,now))
            for (row in seeds.filter { it.id in fixture.itemIds }) {
                val id=row.id
                sql.execSQL("INSERT INTO item (id,name,spec,unit,barcode,category_id,quantity,low_threshold,image_uri,note,expiry_enabled,production_date,shelf_life_days,created_at,updated_at,deleted_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(id,"QA stock $id","QA spec $id",row.unit,null,31L,row.quantity,row.threshold,null,null,0,null,null,now,now,if(row.deleted) now else null))
                val initial=if(row.quantity==0.0) 2.0 else row.quantity
                sql.execSQL("INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(id*10L+1L,id,"IN",initial,0.0,initial,null,null,"QA seed $id",null,now))
                if(row.quantity==0.0) {
                    sql.execSQL("INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                        arrayOf<Any?>(id*10L+2L,id,"OUT",-initial,initial,0.0,null,"MANUAL","QA depletion $id",null,now))
                }
            }
            sql.execSQL("INSERT INTO category_rule (id,token,category_id,weight,source,hit_count,updated_at) VALUES (?,?,?,?,?,?,?)",
                arrayOf<Any?>(41L,"qa",31L,1.0,"learned",1,now))
            sql.execSQL("INSERT INTO form_memo ([key],value,updated_at) VALUES (?,?,?)",
                arrayOf<Any?>("seed_version","2",now))
            sql.execSQL("INSERT INTO barcode_memo (id,barcode,name,brand,spec,category_id,hit_count,source,updated_at) VALUES (?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(51L,"QA0001","QA stock",null,null,31L,1,"local",now))
        }
    }

    private fun tagged(tag: String) = compose.onNodeWithTag(tag)
    private fun list() = tagged(listTag).assertIsDisplayed()
    private data class Geometry(val full: Rect,val clipped: Rect)
    private fun geometry(node: SemanticsNode): Geometry {
        val p=node.positionInRoot
        return Geometry(Rect(p.x,p.y,p.x+node.size.width,p.y+node.size.height),node.boundsInRoot)
    }
    private fun contains(a: Rect,b: Rect): Boolean =
        b.left>=a.left-1f && b.top>=a.top-1f && b.right<=a.right+1f && b.bottom<=a.bottom+1f
    private fun whole(g: Geometry) = contains(g.full,g.clipped) && contains(g.clipped,g.full)

    private fun control(tag: String,label: String): SemanticsNodeInteraction {
        compose.onAllNodesWithTag(tag).assertCountEquals(1)
        val n=tagged(tag).assertIsDisplayed().assertIsEnabled().assertHasClickAction()
        val g=geometry(n.fetchSemanticsNode())
        check(whole(g) && g.clipped.width>=108f && g.clipped.height>=108f)
        val match=hasText(label,substring=false,ignoreCase=false) and hasAnyAncestor(hasTestTag(tag))
        compose.onAllNodes(match,useUnmergedTree=true).assertCountEquals(1)
        val child=compose.onNode(match,useUnmergedTree=true).assertIsDisplayed().assertTextEquals(label)
        val layouts=mutableListOf<TextLayoutResult>()
        child.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { f -> check(f(layouts)) }
        check(layouts.size==1)
        val layout=layouts.single()
        check(layout.layoutInput.text.text==label && layout.lineCount>0 && !layout.hasVisualOverflow &&
            (0 until layout.lineCount).none { layout.isLineEllipsized(it) })
        val cg=geometry(child.fetchSemanticsNode())
        check(whole(cg) && contains(g.clipped,cg.full) &&
            kotlin.math.abs(cg.full.width-layout.size.width)<=1f &&
            kotlin.math.abs(cg.full.height-layout.size.height)<=1f)
        return n
    }
    private fun label(band:String,n:Int,en:Boolean):String = when(band) {
        "all" -> if(en) "All · $n" else "全部 · $n"
        "depleted" -> if(en) "Depleted · $n" else "已用完 · $n"
        "below" -> if(en) "Below threshold · $n" else "低于阈值 · $n"
        "at_threshold" -> if(en) "At threshold · $n" else "达到阈值 · $n"
        else -> error("qa_band")
    }
    private val bands=listOf("all","depleted","below","at_threshold")
    private fun option(f:Fixture,band:String,en:Boolean):SemanticsNodeInteraction {
        list().performScrollToKey("filter-"+band.uppercase(java.util.Locale.ROOT))
        return control("restock.filter.$band",label(band,f.forBand(band).size,en))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.RadioButton))
    }

    private fun waitReady(f:Fixture) {
        compose.waitUntil(20_000) {
            compose.onAllNodesWithTag("restock.dialog").fetchSemanticsNodes().size==1
        }
        compose.waitUntil(20_000) {
            val nodes=compose.onAllNodesWithTag(listTag).fetchSemanticsNodes()
            nodes.size==1 && runCatching {
                val index=nodes.single().config[SemanticsProperties.IndexForKey]
                compose.runOnIdle { index("ready")==1 && index("loading")==-1 }
            }.getOrDefault(false)
        }
        list().performScrollToKey("ready")
        tagged(if(f.rows.isEmpty())"restock.empty" else "restock.ready").assertIsDisplayed()
        list().performScrollToKey("filter-count")
    }

    private data class ExpectedRow(val statusZh:String,val statusEn:String,
        val unitZh:String,val unitEn:String,val q:String,val t:String,val d:String)
    private fun expectedRow(id:Long):ExpectedRow = when(id) {
        101L -> ExpectedRow("已用完","Depleted","件","pcs","0","2","2")
        102L -> ExpectedRow("低于阈值","Below threshold","克","g","1.25","3.5","2.25")
        103L -> ExpectedRow("达到阈值","At threshold","毫升","ml","2","2","0")
        104L -> ExpectedRow("已用完","Depleted","瓶","bottle","0","1","1")
        else -> error("qa_row")
    }

    private fun row(id:Long,en:Boolean) {
        val e=expectedRow(id)
        val unit=if(en)e.unitEn else e.unitZh
        list().performScrollToKey(id)
        fun field(name:String,value:String) {
            val finder=hasTestTag("restock.$name.$id") and hasAnyAncestor(hasTestTag("restock.item.$id"))
            compose.onAllNodes(finder,useUnmergedTree=true).assertCountEquals(1)
            compose.onNode(finder,useUnmergedTree=true).performScrollTo().assertIsDisplayed().assertTextEquals(value)
        }
        field("name","QA stock $id")
        field("spec","QA spec $id")
        field("level",if(en)e.statusEn else e.statusZh)
        field("quantity",if(en)"Recorded stock: ${e.q} $unit" else "账面库存：${e.q} $unit")
        field("threshold",if(en)"Stock threshold: ${e.t} $unit" else "库存阈值：${e.t} $unit")
        field("difference",if(en)"Shortfall to threshold: ${e.d} $unit" else "与阈值差额：${e.d} $unit")
    }

    private fun bottom(en:Boolean):List<Rect> {
        val refresh=geometry(control("restock.refresh",if(en)"Refresh" else "刷新").fetchSemanticsNode()).clipped
        val close=geometry(control("restock.close",if(en)"Close" else "关闭").fetchSemanticsNode()).clipped
        val viewport=geometry(list().fetchSemanticsNode()).clipped
        check(viewport.bottom<=refresh.top+1f && refresh.bottom<=close.top+1f)
        return listOf(refresh,close,viewport)
    }

    private fun verify(f:Fixture,selected:String,en:Boolean,layout:Boolean = false) {
        val expected=f.forBand(selected)
        val fixed=if(layout) bottom(en) else null
        list().performScrollToKey("ready")
        if(f.rows.isNotEmpty()) tagged("restock.ready").assertIsDisplayed().assertTextEquals(
            if(en) "${f.rows.size} item records" else "共 ${f.rows.size} 条商品记录")
        list().performScrollToKey("filter-count")
        tagged("restock.filter.count").assertIsDisplayed().assertTextEquals(
            if(en) "Showing ${expected.size} of ${f.rows.size} item records" else "显示 ${expected.size} / ${f.rows.size} 条商品记录")
        val index=list().fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
        compose.runOnIdle {
            check(index("ready")==1 && index("filter-count")==2)
            check(index("filter-heading")==if(f.rows.isEmpty()) -1 else 3)
            bands.forEachIndexed { i,b -> check(index("filter-"+b.uppercase(java.util.Locale.ROOT))==if(f.rows.isEmpty()) -1 else 4+i) }
            check(index("filter-zero-counts")==if(f.rows.isEmpty()) 3 else -1)
            check(index("filter-empty")==if(f.rows.isNotEmpty() && expected.isEmpty()) 8 else -1)
            for (id in allIds) {
                val pos=expected.indexOf(id)
                check(index(id)==if(pos<0) -1 else 8+pos)
            }
        }
        if(f.rows.isEmpty()) {
            list().performScrollToKey("ready")
            tagged("restock.empty").assertIsDisplayed().assertTextEquals(if(en)
                "No items are at or below their configured thresholds." else "没有商品处于已设置阈值或以下。")
            list().performScrollToKey("filter-zero-counts")
            tagged("restock.filter.zeroCounts").assertIsDisplayed().assertTextEquals(if(en)
                "Depleted 0 · Below threshold 0 · At threshold 0" else "已用完 0 · 低于阈值 0 · 达到阈值 0")
        } else {
            for (band in bands) {
                val item=option(f,band,en)
                if(band==selected) item.assertIsSelected() else item.assertIsNotSelected()
            }
            if(expected.isEmpty()) {
                list().performScrollToKey("filter-empty")
                tagged("restock.filter.empty").assertIsDisplayed().assertTextEquals(
                    if(en) "No item records with this status in this review." else "本次清单中没有该状态的商品记录。")
            }
            for(id in expected) row(id,en)
        }
        if(fixed!=null) check(bottom(en)==fixed)
    }
    private fun open(f:Fixture,en:Boolean) {
        check(vm.inventory.value.allowsRestockAfterExpiry)
        control("restock.open",if(en)"Restock" else "补货清单").performClick()
        waitReady(f)
    }
    private fun close(en:Boolean) {
        control("restock.close",if(en)"Close" else "关闭").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("restock.dialog").fetchSemanticsNodes().isEmpty() }
        tagged("restock.open").assertIsDisplayed().assertIsEnabled()
    }
    private fun case(f:Fixture,en:Boolean) {
        val phase=if(en)"EN" else "ZH"
        open(f,en);marker(phase+"_OPEN_READY")
        verify(f,"all",en,true);marker(phase+(if(f.rows.isEmpty()) "_TRUE_EMPTY_EXACT" else "_ALL_EXACT"))
        if(f.rows.isNotEmpty()) {
            for (band in bands.drop(1)) {
                option(f,band,en).performClick()
                verify(f,band,en)
                marker(phase+"_"+band.uppercase(java.util.Locale.ROOT)+(if(f.forBand(band).isEmpty()) "_EMPTY_EXACT" else "_EXACT"))
            }
            option(f,"all",en).performClick();verify(f,"all",en);marker(phase+"_ALL_RESET")
            option(f,"depleted",en).performClick();verify(f,"depleted",en)
        }
        control("restock.refresh",if(en)"Refresh" else "刷新").performClick()
        waitReady(f)
        verify(f,"all",en,true);marker(phase+(if(f.rows.isEmpty()) "_REFRESH_RETURN_EMPTY" else "_REFRESH_RESET"))
        if(f.rows.isNotEmpty()) {
            option(f,"below",en).performClick();verify(f,"below",en)
        }
        close(en);open(f,en);verify(f,"all",en,true);marker(phase+(if(f.rows.isEmpty()) "_REENTRY_EMPTY" else "_REENTRY_RESET"))
        close(en);marker(phase+"_CLOSED")
    }

    @Test fun actualRestockStatusFiltersBilingualNoWrite() {
        marker("BODY")
        fresh()
        val f=fixture(checkNotNull(InstrumentationRegistry.getArguments().getString("profile")))
        val db=AppDatabase.get(context)
        val now=System.currentTimeMillis()
        seed(db,f,now)
        val seeded=snapshot(db)
        val expectedRecordIds=seeds.filter { it.id in f.itemIds }.flatMap { row ->
            if(row.quantity==0.0) listOf(row.id*10L+1L,row.id*10L+2L) else listOf(row.id*10L+1L)
        }
        check(seeded.getValue("item").map { it.first() }==f.itemIds.map { Cell(Cursor.FIELD_TYPE_INTEGER,it) })
        check(seeded.getValue("stock_record").map { it.first() }==expectedRecordIds.map { Cell(Cursor.FIELD_TYPE_INTEGER,it) })
        marker("SEED_EXACT")
        lateinit var finalPrefs:Map<String,String>
        val langPrefs=context.getSharedPreferences("i18n",Context.MODE_PRIVATE)
        lateinit var finalLang:Map<String,*>
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { vm=ViewModelProvider(it)[MainViewModel::class.java]
                val c=it.resources.configuration
                val width=when(f.profile) {"240-1"->240;"320-2"->320;else->400}
                check(c.screenWidthDp==width && c.fontScale==(if(f.profile=="320-2") 2f else 1f))
                check(c.densityDpi==360)
            }
            compose.waitUntil(20_000) {
                val current=vm.inventory.value
                vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable &&
                    vm.settings.value.currentVersion=="1.4.3" && I18n.lang==Lang.ZH &&
                    current.launchExpiryDecision==LaunchExpiryDecision.RESOLVED && current.expiredDialogShown &&
                    current.expiredOnLaunch.isEmpty() && current.allowsRestockAfterExpiry
            }
            check(snapshot(db)==seeded)
            val zhPrefs=prefs()
            val zhLang=langPrefs.all.toMap()
            check(zhLang.isEmpty() || zhLang==mapOf("lang" to "zh"))
            marker("STARTUP_RESOLVED_EXACT")
            compose.onAllNodes(isDialog(),useUnmergedTree=true).assertCountEquals(0)
            marker("STARTUP_EMPTY_NO_MODAL")
            check(vm.inventory.value.expiredOnLaunch.isEmpty() && snapshot(db)==seeded &&
                prefs()==zhPrefs && langPrefs.all==zhLang)
            marker("STARTUP_ADMISSION_NO_WRITE")
            case(f,false)
            check(snapshot(db)==seeded && prefs()==zhPrefs && langPrefs.all==zhLang)
            marker("ZH_SOURCE_UNCHANGED")
            compose.onAllNodesWithText("EN").assertCountEquals(1)
            compose.onNodeWithText("EN").assertIsDisplayed().assertHasClickAction().performClick()
            compose.waitUntil(10_000) { I18n.lang==Lang.EN && langPrefs.all==mapOf("lang" to "en") &&
                runCatching { prefs()["i18n.xml"] }.getOrNull()?.let { it!=zhPrefs["i18n.xml"] }==true }
            finalPrefs=prefs()
            finalLang=langPrefs.all.toMap()
            check(finalLang==mapOf("lang" to "en"))
            check(finalPrefs.filterKeys { it!="i18n.xml" }==zhPrefs.filterKeys { it!="i18n.xml" })
            marker("LANGUAGE_SWITCH")
            case(f,true)
            check(snapshot(db)==seeded && prefs()==finalPrefs && langPrefs.all==finalLang)
            marker("EN_SOURCE_UNCHANGED")
        }
        check(snapshot(db)==seeded && prefs()==finalPrefs && langPrefs.all==finalLang && System.currentTimeMillis()-now in 0..day/4)
        marker("TERMINAL_TYPED_SCHEMA_SEQUENCE_UNCHANGED")
    }
}
