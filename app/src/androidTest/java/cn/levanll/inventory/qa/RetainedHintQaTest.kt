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
class RetainedHintQaTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = inst.targetContext
    private lateinit var vm: MainViewModel
    private val device get() = UiDevice.getInstance(inst)
    private val allActive = listOf(104L,106L)
    private val allRetained = listOf(102L,101L,105L)
    private val literal = "%_!"
    private val knownIds = (101L..106L).toList()

    private fun marker(value: String) {
        inst.sendStatus(2, android.os.Bundle().apply { putString("qa_retained_marker", value) })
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

    private fun seed(db:AppDatabase, now:Long)=runBlocking {
        db.withTransaction {
            val sql=db.openHelper.writableDatabase
            for ((id,name,sort) in listOf(Triple(31L,"QA Used",100),Triple(32L,"QA Mixed",101),Triple(33L,"QA Active",102))) {
                sql.execSQL("INSERT INTO category (id,name,parent_id,depth,source,icon,sort,created_at) VALUES (?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(id,name,null,1,"user",null,sort,now))
            }
            fun item(id:Long,name:String,cat:Long,qty:Double,deleted:Long?=null) {
                sql.execSQL("INSERT INTO item (id,name,spec,unit,barcode,category_id,quantity,low_threshold,image_uri,note,expiry_enabled,production_date,shelf_life_days,created_at,updated_at,deleted_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(id,name,"","件",null,cat,qty,0.0,null,null,0,null,null,now-1000,now-500+id,deleted))
                val initial=if(qty==0.0) 1.0 else qty
                sql.execSQL("INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(id*10,id,"IN",initial,0.0,initial,null,null,"QA seed",null,now-1000))
                if(qty==0.0) sql.execSQL("INSERT INTO stock_record (id,item_id,type,delta,before_qty,after_qty,batch_id,reason,note,reverted_by,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(id*10+1,id,"OUT",-1.0,1.0,0.0,null,null,"QA seed",null,now))
            }
            item(101L,"QA Retained %_!",31L,0.0)
            item(102L,"QA Retained Other",31L,0.0)
            item(103L,"QA Deleted %_!",31L,0.0,now)
            item(104L,"QA Active Mixed",32L,2.0)
            item(105L,"QA Mixed %_!",32L,0.0)
            item(106L,"QA Active Other",33L,1.0)
            sql.execSQL("INSERT INTO category_rule (id,token,category_id,weight,source,hit_count,updated_at) VALUES (?,?,?,?,?,?,?)",
                arrayOf<Any?>(41L,"qa",32L,1.0,"learned",1,now))
            sql.execSQL("INSERT INTO form_memo ([key],value,updated_at) VALUES (?,?,?)",
                arrayOf<Any?>("seed_version","2",now))
            sql.execSQL("INSERT INTO barcode_memo (id,barcode,name,brand,spec,category_id,hit_count,source,updated_at) VALUES (?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(51L,"QA0001","QA Active Mixed",null,null,32L,1,"local",now))
        }
    }

    private fun state(kw:String="",cat:Long?=null,hierarchy:Long?=null,active:List<Long>,used:List<Long>,expanded:Boolean=false) {
        compose.waitUntil(20_000) {
            val v=vm.inventory.value
            v.ownsVisibleRows && !v.loading && !v.filterLoadFailed && !v.hasMoreInStockMatches &&
                v.allowsRestockAfterExpiry && v.keyword==kw && v.selectedCat==cat &&
                v.hierarchySelection?.selectedId==hierarchy && v.items.map { it.id }==active &&
                v.usedUp.map { it.id }==used && v.usedUp.all { it.quantity==0.0 } &&
                v.usedUpExpanded==expanded
        }
    }
    private fun tagged(tag:String)=compose.onNodeWithTag(tag)
    private fun list():SemanticsNodeInteraction {
        val matcher=SemanticsMatcher.keyIsDefined(SemanticsProperties.IndexForKey) and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasScrollAction()
        compose.onAllNodes(matcher).assertCountEquals(1)
        return compose.onNode(matcher).assertIsDisplayed()
    }
    private data class Geometry(val full:Rect,val clipped:Rect)
    private fun geometry(n:SemanticsNode):Geometry {
        val p=n.positionInRoot
        return Geometry(Rect(p.x,p.y,p.x+n.size.width,p.y+n.size.height),n.boundsInRoot)
    }
    private fun contains(a:Rect,b:Rect)=b.left>=a.left-1f && b.top>=a.top-1f && b.right<=a.right+1f && b.bottom<=a.bottom+1f
    private fun whole(g:Geometry)=contains(g.full,g.clipped) && contains(g.clipped,g.full)
    private fun measured(child:SemanticsNodeInteraction,label:String,outer:Rect?=null) {
        child.assertIsDisplayed().assertTextEquals(label)
        val layouts=mutableListOf<TextLayoutResult>()
        child.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { f->check(f(layouts)) }
        check(layouts.size==1)
        val x=layouts.single(); val g=geometry(child.fetchSemanticsNode())
        check(x.layoutInput.text.text==label && x.lineCount>0 && !x.hasVisualOverflow &&
            (0 until x.lineCount).none { x.isLineEllipsized(it) })
        check(whole(g) && (outer==null || contains(outer,g.full)) &&
            kotlin.math.abs(g.full.width-x.size.width)<=1f && kotlin.math.abs(g.full.height-x.size.height)<=1f)
    }
    private fun keyedHint(count:Int,expanded:Boolean,en:Boolean) {
        list().performScrollToKey("usedup_filter_hint")
        measured(tagged("inventory.used-up-only-hint"),if(en)
            "This read found no in-stock matches. Retained used-up matches: $count."
            else "本次读取没有匹配的在库商品。已用完记录匹配数：$count。")
        if(!expanded) {
            list().performScrollToKey("usedup_filter_hint_expand")
            measured(tagged("inventory.used-up-only-expand-hint"),if(en)"Expand Used up below to view." else "展开下方已用完分区查看。")
        }
    }
    private fun header(count:Int,expanded:Boolean,en:Boolean):SemanticsNodeInteraction {
        list().performScrollToKey("usedup_header")
        compose.onAllNodesWithTag("used-up.header").assertCountEquals(1)
        val h=tagged("used-up.header").assertIsDisplayed().assertIsEnabled().assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Button))
        val g=geometry(h.fetchSemanticsNode())
        check(whole(g) && g.clipped.width>=108f && g.clipped.height>=108f)
        fun label(value:String) {
            val match=hasText(value,substring=false,ignoreCase=false) and hasAnyAncestor(hasTestTag("used-up.header"))
            compose.onAllNodes(match,useUnmergedTree=true).assertCountEquals(1)
            measured(compose.onNode(match,useUnmergedTree=true),value,g.clipped)
        }
        label(if(en)"Used up · $count" else "已用完 · $count 种")
        label(if(en)"Records only" else "仅保留记录")
        val arrow=hasContentDescription(if(en) {if(expanded)"Collapse used-up" else "Expand used-up"}
            else {if(expanded)"收起已用完" else "展开已用完"}) and hasAnyAncestor(hasTestTag("used-up.header"))
        compose.onAllNodes(arrow,useUnmergedTree=true).assertCountEquals(1)
        compose.onNode(arrow,useUnmergedTree=true).assertIsDisplayed()
        tagged("restock.open").assertIsDisplayed()
        tagged("expiry.review.open").assertIsDisplayed()
        compose.onNodeWithContentDescription(if(en)"Add Stock" else "入库").assertIsDisplayed()
        return h
    }
    private fun keys(used:List<Long>,expanded:Boolean,hint:Boolean) {
        val idx=list().fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
        compose.runOnIdle {
            val head=idx("usedup_header")
            if(used.isEmpty()) check(head==-1) else check(head>=0)
            check(idx("usedup_filter_hint")==if(hint) 0 else -1)
            check(idx("usedup_filter_hint_expand")==if(hint && !expanded) 1 else -1)
            if(hint) check(head==if(expanded) 1 else 2)
            for(id in knownIds) {
                val p=used.indexOf(id)
                check(idx("used_$id")==if(expanded && p>=0) head+p+1 else -1)
            }
        }
    }
    private fun row(id:Long,en:Boolean) {
        val name=when(id) {101L->"QA Retained %_!";102L->"QA Retained Other";105L->"QA Mixed %_!";else->error("qa_row")}
        list().performScrollToKey("used_$id")
        tagged("used-up.card.$id").assertIsDisplayed()
        val title=hasText(name,substring=false,ignoreCase=false) and hasAnyAncestor(hasTestTag("used-up.card.$id"))
        compose.onAllNodes(title,useUnmergedTree=true).assertCountEquals(1)
        compose.onNode(title,useUnmergedTree=true).assertIsDisplayed()
        tagged("physical-count.entry.$id").performScrollTo().assertIsDisplayed().assertContentDescriptionEquals(
            if(en)"Count physical stock: $name, recorded 0 pcs" else "实盘盘点：$name，账面数量 0 件")
    }
    private fun checkHeader(kw:String="",cat:Long?=null,hierarchy:Long?=null,active:List<Long>,used:List<Long>,hint:Boolean,en:Boolean) {
        state(kw,cat,hierarchy,active,used)
        keys(used,false,hint)
        if(hint) keyedHint(used.size,false,en)
        header(used.size,false,en).performClick()
        state(kw,cat,hierarchy,active,used,true)
        keys(used,true,hint)
        if(hint) keyedHint(used.size,true,en)
        for(id in used) row(id,en)
        header(used.size,true,en).performClick()
        state(kw,cat,hierarchy,active,used,false)
        keys(used,false,hint)
        if(hint) keyedHint(used.size,false,en)
        header(used.size,false,en)
    }
    private fun chip(id:Long?,label:String) {
        val row=SemanticsMatcher.keyIsDefined(SemanticsProperties.IndexForKey) and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and hasScrollAction()
        compose.onAllNodes(row).assertCountEquals(1)
        val nav=compose.onNode(row)
        if(id!=null) nav.performScrollToKey(id)
        else nav.performScrollToIndex(0)
        val match=hasText(label,substring=false,ignoreCase=false) and SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.RadioButton)
        compose.onAllNodes(match).assertCountEquals(1)
        compose.onNode(match).assertIsDisplayed().assertIsEnabled().assertHasClickAction().performClick()
    }
    private fun chooseUsedCategory() {
        tagged("hierarchy-picker.open").assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(20_000) {
            val nodes=compose.onAllNodesWithTag("hierarchy-picker.list").fetchSemanticsNodes()
            nodes.size==1 && runCatching {
                val idx=nodes.single().config[SemanticsProperties.IndexForKey]
                compose.runOnIdle { idx(31L)>=0 }
            }.getOrDefault(false)
        }
        tagged("hierarchy-picker.list").performScrollToKey(31L)
        tagged("hierarchy-picker.row.31").assertIsDisplayed()
        val known=hasText("QA Used",substring=false,ignoreCase=false) and hasAnyAncestor(hasTestTag("hierarchy-picker.row.31"))
        compose.onAllNodes(known,useUnmergedTree=true).assertCountEquals(1)
        compose.onNode(known,useUnmergedTree=true).assertIsDisplayed()
        tagged("hierarchy-picker.choose.31").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("hierarchy-picker.dialog").fetchSemanticsNodes().isEmpty() }
        state(hierarchy=31L,active=emptyList(),used=listOf(102L,101L))
    }
    private fun clearHierarchy() {
        check(vm.inventory.value.hierarchySelection?.selectedId==31L)
        tagged("hierarchy-picker.open").assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("hierarchy-picker.clear").fetchSemanticsNodes().size==1 }
        tagged("hierarchy-picker.clear").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("hierarchy-picker.dialog").fetchSemanticsNodes().isEmpty() }
        state(active=allActive,used=allRetained)
    }
    private fun ime(scenario:ActivityScenario<MainActivity>):Boolean {
        var visible=false
        scenario.onActivity { visible=it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime())==true }
        return visible
    }
    private fun queryOnce(scenario:ActivityScenario<MainActivity>) {
        val ph="名称/规格/完整条码"
        val matcher=hasSetTextAction() and (hasText(ph) or hasAnyDescendant(hasText(ph)))
        compose.onAllNodes(matcher,useUnmergedTree=true).assertCountEquals(1)
        val initial=compose.onNode(matcher,useUnmergedTree=true).assertIsDisplayed().assertIsEnabled()
        val id=initial.fetchSemanticsNode().id
        val bound=SemanticsMatcher("same inventory search node") { it.id==id } and hasSetTextAction()
        val field=compose.onNode(bound,useUnmergedTree=true)
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText,AnnotatedString("")))
        field.performClick()
        compose.waitUntil(10_000) { ime(scenario) }
        check(device.currentPackageName==context.packageName)
        field.assertIsFocused()
        marker("LITERAL_FIELD_FOCUS_IME")
        field.assertIsFocused().performTextReplacement(literal)
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText,AnnotatedString(literal)))
        marker("LITERAL_VALUE_EXACT")
        compose.waitUntil(10_000) { vm.inventory.value.keyword==literal }
        check(ime(scenario) && device.currentPackageName==context.packageName && I18n.lang==Lang.ZH)
        compose.onAllNodes(isDialog(),useUnmergedTree=true).assertCountEquals(0)
        tagged("hierarchy-picker.open").assertIsDisplayed()
        field.assertIsFocused()
        check(device.pressBack())
        compose.waitUntil(10_000) { !ime(scenario) }
        state(kw=literal,active=emptyList(),used=listOf(101L,105L))
        marker("LITERAL_BACK_OWNED")
    }
    private fun switchEnglish(before:Map<String,String>):Map<String,String> {
        compose.onAllNodesWithText("EN").assertCountEquals(1)
        compose.onNodeWithText("EN").assertIsDisplayed().assertHasClickAction().performClick()
        compose.waitUntil(10_000) { I18n.lang==Lang.EN &&
            runCatching { prefs()["i18n.xml"] }.getOrNull()?.let { it!=before["i18n.xml"] }==true }
        val en=prefs()
        check(en.filterKeys { it!="i18n.xml" }==before.filterKeys { it!="i18n.xml" })
        marker("LANGUAGE_SWITCH")
        return en
    }

    @Test fun actualRetainedHintBilingualNoWrite() {
        marker("BODY")
        fresh()
        val profile=checkNotNull(InstrumentationRegistry.getArguments().getString("profile"))
        check(profile in setOf("240-1","320-2","400-1"))
        val db=AppDatabase.get(context)
        val now=System.currentTimeMillis()
        seed(db,now)
        val seeded=snapshot(db)
        check(seeded.getValue("item").size==6 && seeded.getValue("stock_record").size==10)
        marker("SEED_EXACT")
        lateinit var finalPrefs:Map<String,String>
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                vm=ViewModelProvider(it)[MainViewModel::class.java]
                val c=it.resources.configuration
                val width=when(profile) {"240-1"->240;"320-2"->320;else->400}
                check(c.screenWidthDp==width && c.fontScale==(if(profile=="320-2")2f else 1f) && c.densityDpi==360)
            }
            compose.waitUntil(20_000) { vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable &&
                vm.settings.value.currentVersion=="1.4.3" && I18n.lang==Lang.ZH &&
                vm.inventory.value.launchExpiryDecision==LaunchExpiryDecision.RESOLVED &&
                vm.inventory.value.allowsRestockAfterExpiry }
            compose.onAllNodes(isDialog(),useUnmergedTree=true).assertCountEquals(0)
            state(active=allActive,used=allRetained)
            check(snapshot(db)==seeded)
            val zh=prefs()
            marker("STARTUP_RESOLVED_EMPTY")
            keys(allRetained,false,false)
            header(3,false,false)
            marker("ZH_DEFAULT_NO_HINT")
            when(profile) {
                "240-1" -> {
                    queryOnce(scenario)
                    checkHeader(kw=literal,active=emptyList(),used=listOf(101L,105L),hint=true,en=false)
                    check(snapshot(db)==seeded && prefs()==zh)
                    marker("ZH_LITERAL_RETAINED_EXACT")
                    finalPrefs=switchEnglish(zh)
                    checkHeader(kw=literal,active=emptyList(),used=listOf(101L,105L),hint=true,en=true)
                    marker("EN_LITERAL_RETAINED_EXACT")
                    chip(33L,"QA Active")
                    state(kw=literal,cat=33L,active=emptyList(),used=emptyList())
                    compose.onNodeWithText("No items to display. Try changing the search or category.").assertIsDisplayed()
                    compose.onAllNodesWithTag("inventory.used-up-only-hint").assertCountEquals(0)
                    compose.onAllNodesWithTag("used-up.header").assertCountEquals(0)
                    marker("EN_TRUE_NO_MATCH")
                    chip(null,"All")
                    state(kw=literal,active=emptyList(),used=listOf(101L,105L))
                    keys(listOf(101L,105L),false,true);keyedHint(2,false,true)
                    marker("EN_LITERAL_REENTRY")
                    compose.onAllNodesWithContentDescription("Clear").assertCountEquals(1)
                    compose.onNodeWithContentDescription("Clear").assertIsDisplayed().assertHasClickAction().performClick()
                    state(active=allActive,used=allRetained)
                    keys(allRetained,false,false)
                    marker("EN_CLEAR_NO_HINT")
                }
                "320-2" -> {
                    chooseUsedCategory()
                    checkHeader(hierarchy=31L,active=emptyList(),used=listOf(102L,101L),hint=true,en=false)
                    check(snapshot(db)==seeded && prefs()==zh)
                    marker("ZH_HIERARCHY_RETAINED_EXACT")
                    finalPrefs=switchEnglish(zh)
                    checkHeader(hierarchy=31L,active=emptyList(),used=listOf(102L,101L),hint=true,en=true)
                    marker("EN_HIERARCHY_RETAINED_EXACT")
                    clearHierarchy()
                    keys(allRetained,false,false)
                    marker("EN_HIERARCHY_CLEAR")
                    chip(32L,"QA Mixed")
                    checkHeader(cat=32L,active=listOf(104L),used=listOf(105L),hint=false,en=true)
                    marker("EN_MIXED_NO_HINT")
                }
                "400-1" -> {
                    checkHeader(active=allActive,used=allRetained,hint=false,en=false)
                    check(snapshot(db)==seeded && prefs()==zh)
                    marker("ZH_DEFAULT_TOGGLE_EXACT")
                    finalPrefs=switchEnglish(zh)
                    checkHeader(active=allActive,used=allRetained,hint=false,en=true)
                    marker("EN_DEFAULT_TOGGLE_EXACT")
                    chip(32L,"QA Mixed")
                    checkHeader(cat=32L,active=listOf(104L),used=listOf(105L),hint=false,en=true)
                    marker("EN_MIXED_NO_HINT")
                    chip(33L,"QA Active")
                    state(cat=33L,active=listOf(106L),used=emptyList())
                    keys(emptyList(),false,false)
                    marker("EN_ACTIVE_ONLY_NO_HINT")
                }
            }
            check(snapshot(db)==seeded && prefs()==finalPrefs)
            marker("EN_SOURCE_UNCHANGED")
        }
        check(snapshot(db)==seeded && prefs()==finalPrefs)
        marker("TERMINAL_TYPED_SCHEMA_SEQUENCE_UNCHANGED")
    }
}
