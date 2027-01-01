package cn.levanll.inventory.qa

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.database.Cursor
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.db.SeedData
import cn.levanll.inventory.data.entity.*
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.*
import cn.levanll.inventory.ui.theme.InventoryTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** Actual InventoryScreen and MainViewModel in an owned offline debug-only
 * Activity, with a fresh synthetic on-disk Room fixture. No stock action,
 * production MainActivity, updater UI, real user data or release signing. */
class JournalInventoryScreenIntegrationActivityTest {
    @get:Rule val compose=createEmptyComposeRule()
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val ctx get()=inst.targetContext
    private data class Profile(val width:Int,val height:Int,val scale:Float)
    private val standard=Profile(1080,1920,1f)
    private val normal=Profile(400,800,1f)
    private val profiles=listOf(normal)
    private data class Fixture(val active:Long,val used:Long,
        val activeIn:Long,val activeOut:Long,val activeAdjust:Long,val usedIn:Long,val usedOut:Long)
    private data class Cell(val kind:Int,val value:Any?)
    private data class Snapshot(val tables:List<List<List<Cell>>>)
    private fun stage(name:String)=inst.sendStatus(2,Bundle().apply{putString("qa_journal_inventory_stage",name)})
    private fun localized(zh:String,en:String)=if(I18n.lang==Lang.ZH)zh else en
    private fun node(tag:String)=compose.onNodeWithTag(tag)
    private fun historyList()=node("item-journal.list")
    private fun inventoryList()=compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        and !hasAnyAncestor(isDialog()))
    private fun reachHistory(tag:String):SemanticsNodeInteraction {
        historyList().performScrollToNode(hasTestTag(tag))
        return node(tag).performScrollTo().assertIsDisplayed()
    }
    private fun reachInventory(tag:String):SemanticsNodeInteraction {
        inventoryList().performScrollToNode(hasTestTag(tag))
        return node(tag).performScrollTo().assertIsDisplayed()
    }
    private fun finite(r:Rect)=listOf(r.left,r.top,r.right,r.bottom).all{it.isFinite()}&&r.width>0f&&r.height>0f
    private fun fit(a:Rect,b:Rect)=finite(a)&&finite(b)&&a.left>=b.left-1f&&a.top>=b.top-1f&&
        a.right<=b.right+1f&&a.bottom<=b.bottom+1f
    private fun same(a:Rect,b:Rect)=abs(a.left-b.left)<=1f&&abs(a.top-b.top)<=1f&&abs(a.right-b.right)<=1f&&abs(a.bottom-b.bottom)<=1f
    private fun full(n:androidx.compose.ui.semantics.SemanticsNode)=Rect(n.positionInRoot.x,n.positionInRoot.y,
        n.positionInRoot.x+n.size.width,n.positionInRoot.y+n.size.height)

    private fun shell(command:String) {
        check(command=="wm size 1080x1920" || command=="wm size 400x800" ||
            command=="settings put system font_scale 1.0")
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(command)).use { input ->
            check(input.read()==-1)
        }
    }
    @Suppress("DEPRECATION")
    private fun physicalProfile(p:Profile):Boolean {
        val display=checkNotNull(checkNotNull(ctx.getSystemService(DisplayManager::class.java))
            .getDisplay(Display.DEFAULT_DISPLAY))
        val size=Point()
        display.getRealSize(size)
        val windowContext=ctx.createDisplayContext(display)
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION,null)
        val maximum=checkNotNull(windowContext.getSystemService(WindowManager::class.java)).maximumWindowMetrics
        val b=maximum.bounds
        return display.displayId==Display.DEFAULT_DISPLAY&&size.x==p.width&&size.y==p.height&&
            b.width()==p.width&&b.height()==p.height&&maximum.density==1f&&p.width<p.height
    }

    private fun actualActivityProfile(activity:JournalFilterQaActivity,p:Profile) {
        val config=activity.resources.configuration
        check(abs(config.screenWidthDp-p.width)<=1&&config.densityDpi==160&&config.fontScale==p.scale&&
            config.orientation==Configuration.ORIENTATION_PORTRAIT&&physicalProfile(p))
        check(!activity.isInMultiWindowMode&&!activity.isInPictureInPictureMode&&
            activity.display?.displayId==Display.DEFAULT_DISPLAY)
        val maximum=activity.windowManager.maximumWindowMetrics
        val current=activity.windowManager.currentWindowMetrics
        val b=current.bounds
        check(maximum.bounds==b&&b.width()==p.width&&b.height()==p.height&&b.width()<b.height()&&
            maximum.density==1f&&current.density==1f)
        // API34 window bounds include decoration areas; Configuration height can exclude bars.
        val inset=current.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        check(inset.left>=0&&inset.top>=0&&inset.right>=0&&inset.bottom>=0&&
            b.width()-inset.left-inset.right>0&&b.height()-inset.top-inset.bottom>0)
        check(config.screenHeightDp in (b.height()-inset.top-inset.bottom-1)..(b.height()+1))
    }

    private fun screen(p:Profile) {
        shell("wm size ${p.width}x${p.height}")
        shell("settings put system font_scale ${p.scale}")
        val deadline=SystemClock.elapsedRealtime()+10000
        do {
            val c=ctx.resources.configuration
            if(abs(c.screenWidthDp-p.width)<=1 && c.densityDpi==160 && c.fontScale==p.scale&&
                c.orientation==Configuration.ORIENTATION_PORTRAIT&&physicalProfile(p))return
            SystemClock.sleep(100)
        } while(SystemClock.elapsedRealtime()<deadline)
        error("QA profile not admitted")
    }


    private suspend fun seed(db:AppDatabase,at:Long):Fixture=db.withTransaction {
        val sql=db.openHelper.readableDatabase
        for(table in listOf("category","category_rule","item","stock_record","form_memo","barcode_memo")){
            sql.query("SELECT COUNT(*) FROM $table").use{q->check(q.moveToFirst()&&q.getLong(0)==0L)}
        }
        val cat=db.categoryDao().insert(CategoryEntity(name="QA integration category",createdAt=at))
        db.categoryDao().insertRule(CategoryRuleEntity(token="qa",categoryId=cat,updatedAt=at))
        db.categoryDao().insertMemo(FormMemoEntity(SeedData.KEY_SEED_VERSION,SeedData.SEED_VERSION.toString(),at))
        db.categoryDao().insertMemo(FormMemoEntity("qa_integration","synthetic",at))
        db.barcodeDao().insert(BarcodeMemoEntity(barcode="QA0001",name="QA synthetic",categoryId=cat,updatedAt=at))
        val active=db.itemDao().insert(ItemEntity(name="QA route active",spec="active fixture",unit="件",
            barcode="QA0001",categoryId=cat,quantity=3.0,createdAt=at,updatedAt=at))
        val used=db.itemDao().insert(ItemEntity(name="QA route used",spec="retained fixture",unit="件",
            categoryId=cat,quantity=0.0,createdAt=at,updatedAt=at))
        suspend fun record(id:Long,type:String,delta:Double,before:Double,after:Double,reason:String,offset:Long):Long =
            db.recordDao().insert(StockRecordEntity(itemId=id,type=type,delta=delta,beforeQty=before,afterQty=after,
                reason=reason,note="QA integration record",createdAt=at+offset))
        val ai=record(active,RecType.IN,3.0,0.0,3.0,"MANUAL",1)
        val ao=record(active,RecType.OUT,-1.0,3.0,2.0,"MANUAL",2)
        val aa=record(active,RecType.ADJUST,1.0,2.0,3.0,"COUNT",3)
        val ui=record(used,RecType.IN,2.0,0.0,2.0,"MANUAL",4)
        val uo=record(used,RecType.OUT,-2.0,2.0,0.0,"MANUAL",5)
        Fixture(active,used,ai,ao,aa,ui,uo)
    }

    private suspend fun snapshot(db:AppDatabase):Snapshot=db.withTransaction {
        val sql=db.openHelper.readableDatabase
        val queries=listOf(
            "SELECT * FROM category ORDER BY id","SELECT * FROM item ORDER BY id",
            "SELECT * FROM stock_record ORDER BY id","SELECT * FROM category_rule ORDER BY id",
            "SELECT * FROM form_memo ORDER BY key","SELECT * FROM barcode_memo ORDER BY id",
            "SELECT name,seq FROM sqlite_sequence ORDER BY name",
            "SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY type,name","PRAGMA user_version")
        val tables=queries.map{q->
            sql.query(q).use{c->
                val rows=ArrayList<List<Cell>>()
                while(c.moveToNext())rows.add((0 until c.columnCount).map{i->
                    val k=c.getType(i)
                    Cell(k,when(k){
                        Cursor.FIELD_TYPE_NULL->null
                        Cursor.FIELD_TYPE_INTEGER->c.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT->c.getDouble(i).toRawBits()
                        Cursor.FIELD_TYPE_STRING->c.getString(i)
                        Cursor.FIELD_TYPE_BLOB->c.getBlob(i).toList()
                        else->error("QA unknown cursor type")
                    })
                })
                rows
            }
        }
        check(tables.take(6).all{it.isNotEmpty()}&&tables[6].size==5&&tables.last()==listOf(listOf(Cell(Cursor.FIELD_TYPE_INTEGER,4L))))
        Snapshot(tables)
    }


    @OptIn(ExperimentalTestApi::class)
    @Test fun actualInventoryScreenJournalActiveAndUsedUp() {
        stage("ADMISSION")
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator")=="true"&&
            Build.VERSION.SDK_INT==34&&Build.HARDWARE=="ranchu"&&Build.MODEL=="sdk_gphone64_x86_64"&&
            Build.FINGERPRINT=="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"&&
            ctx.packageName=="cn.levanll.inventory"&&inst.context.packageName=="cn.levanll.inventory.test"&&
            (ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)!=0&&
            !ctx.getDatabasePath("inventory.db").exists())
        val prefs=ctx.getSharedPreferences("i18n",Context.MODE_PRIVATE)
        val updatePrefs=ctx.getSharedPreferences("update_check",Context.MODE_PRIVATE)
        val updateFile=File(ctx.applicationInfo.dataDir,"shared_prefs/update_check.xml")
        check(updatePrefs.all.isEmpty()&&!updateFile.exists())
        check(prefs.edit().putString("lang","en").putString("qa_marker","synthetic").commit())
        inst.runOnMainSync{I18n.init(ctx);I18n.set(Lang.EN)}
        val baselinePrefs=prefs.all.toMap()
        check(baselinePrefs["lang"]=="en")
        val db=AppDatabase.get(ctx)
        try {
            stage("FIXTURE")
            val fixture=runBlocking(Dispatchers.IO){seed(db,1760000000000L)}
            stage("SNAPSHOT")
            val before=runBlocking(Dispatchers.IO){snapshot(db)}
            check(before.tables[1].size==2&&before.tables[2].size==5&&ctx.getDatabasePath("inventory.db").exists())
            try {
                stage("PROFILE_SETUP")
                screen(normal)
                ActivityScenario.launch(JournalFilterQaActivity::class.java).use{scenario->
                    lateinit var vm:MainViewModel
                    var openInbound=0
                    scenario.onActivity{activity->
                        actualActivityProfile(activity,normal)
                        vm=ViewModelProvider(activity)[MainViewModel::class.java]
                        activity.setContent {
                            InventoryTheme {
                                InventoryScreen(vm,onOpenInbound={openInbound++})
                            }
                        }
                    }
                    fun ready() {
                        compose.waitUntil(20000){
                            val inv=vm.inventory.value
                            val setting=vm.settings.value
                            inv.ownsVisibleRows&&!inv.loading&&!inv.filterLoadFailed&&
                                inv.expiredOnLaunch.isEmpty()&&inv.launchExpiryDecision==LaunchExpiryDecision.RESOLVED&&
                                inv.items.map{it.id}==listOf(fixture.active)&&inv.usedUp.map{it.id}==listOf(fixture.used)&&
                                setting.consentLoaded&&!setting.updateChannelAvailable&&!setting.checking
                        }
                        compose.waitForIdle()
                        val inv=vm.inventory.value
                        check(inv.items.single().quantity==3.0&&inv.usedUp.single().quantity==0.0&&openInbound==0)
                    }
                    fun stable(lang:Lang){
                        ready()
                        check(runBlocking(Dispatchers.IO){snapshot(db)}==before&&
                            prefs.all==(baselinePrefs+("lang" to lang.code))&&
                            updatePrefs.all.isEmpty()&&!updateFile.exists()&&ctx.getDatabasePath("inventory.db").exists()&&
                            openInbound==0)
                    }
                    fun closed(){
                        compose.waitUntil(10000){compose.onAllNodesWithTag("item-journal.dialog").fetchSemanticsNodes().isEmpty()}
                    }
                    fun open(id:Long,name:String){
                        closed()
                        val entry=reachInventory("item-journal.open.$id").assertIsEnabled().assertHasClickAction()
                        val n=entry.fetchSemanticsNode()
                        val outer=inventoryList().fetchSemanticsNode().boundsInRoot
                        check(n.config[SemanticsProperties.Role]==Role.Button&&same(n.boundsInRoot,full(n))&&
                            fit(n.boundsInRoot,outer)&&fit(n.touchBoundsInRoot,outer)&&
                            n.touchBoundsInRoot.width>=47f&&n.touchBoundsInRoot.height>=47f)
                        entry.performClick()
                        compose.waitUntil(10000){compose.onAllNodesWithTag("item-journal.current.id").fetchSemanticsNodes().size==1}
                        reachHistory("item-journal.current.id").assertTextEquals(localized("商品 #$id","Item #$id"))
                        reachHistory("item-journal.current.name").assertTextEquals(name)
                        node("item-journal.unavailable").assertDoesNotExist()
                    }
                    fun close(){
                        node("item-journal.close").assertIsDisplayed().performClick()
                        closed()
                    }
                    fun count(shown:Int,total:Int){
                        reachHistory("item-journal.filter.count").assertTextEquals(localized(
                            "显示 $shown / $total 条本次读取的流水","Showing $shown of $total records from this read"))
                    }
                    fun chip(f:JournalMovementFilter)=reachHistory("item-journal.filter.${f.tag}")
                    fun label(f:JournalMovementFilter)=when(f){
                        JournalMovementFilter.ALL->localized("全部","All")
                        JournalMovementFilter.INBOUND->localized("入库","Inbound")
                        JournalMovementFilter.OUTBOUND->localized("出库","Outbound")
                        JournalMovementFilter.ADJUSTMENT->localized("调整","Adjustment")
                        JournalMovementFilter.UNKNOWN->localized("未知","Unknown")
                    }
                    fun assertAll(total:Int,ids:List<Long>){
                        chip(JournalMovementFilter.ALL).assertTextEquals(label(JournalMovementFilter.ALL)).assertIsSelected()
                        count(total,total)
                        ids.forEach{reachHistory("item-journal.record.$it")}
                    }
                    fun choose(f:JournalMovementFilter,ids:List<Long>,total:Int){
                        val c=chip(f).assertTextEquals(label(f)).assertIsEnabled().assertHasClickAction()
                        val n=c.fetchSemanticsNode()
                        check(n.config[SemanticsProperties.Role]==Role.Checkbox)
                        c.performClick()
                        chip(f).assertIsSelected()
                        count(ids.size,total)
                        if(ids.isEmpty()){
                            reachHistory("item-journal.filter.empty").assertTextEquals(localized(
                                "本次读取的流水中没有符合筛选的记录；更早记录可能未读取。",
                                "No matching records in this read; older records may not have been loaded."))
                            node("item-journal.empty").assertDoesNotExist()
                        }else ids.forEach{reachHistory("item-journal.record.$it")}
                    }
                    stage("MAIN_READY");stable(Lang.EN)
                    for(lang in listOf(Lang.ZH,Lang.EN)){
                        val p=lang.name
                        stage(p+"_LANGUAGE");compose.runOnIdle{I18n.set(lang)};compose.waitForIdle()
                        scenario.onActivity{actualActivityProfile(it,normal)}
                        ready()
                        check(!vm.inventory.value.usedUpExpanded)
                        stage(p+"_ACTIVE_OPEN");open(fixture.active,"QA route active")
                        stage(p+"_ACTIVE_ALL");assertAll(3,listOf(fixture.activeAdjust,fixture.activeOut,fixture.activeIn))
                        stage(p+"_ACTIVE_OUT");choose(JournalMovementFilter.OUTBOUND,listOf(fixture.activeOut),3)
                        stage(p+"_ACTIVE_ADJUST");choose(JournalMovementFilter.ADJUSTMENT,listOf(fixture.activeAdjust),3)
                        stage(p+"_ACTIVE_REREAD");node("item-journal.reread").assertIsDisplayed().performClick()
                        compose.waitUntil(10000){
                            compose.onAllNodesWithTag("item-journal.dialog").fetchSemanticsNodes().size==1&&
                                compose.onAllNodesWithTag("item-journal.loading").fetchSemanticsNodes().isEmpty()&&
                                compose.onAllNodesWithTag("item-journal.unavailable").fetchSemanticsNodes().isEmpty()
                        }
                        assertAll(3,listOf(fixture.activeAdjust,fixture.activeOut,fixture.activeIn))
                        stage(p+"_ACTIVE_CLOSE");close();stable(lang)
                        stage(p+"_USED_HEADER");reachInventory("used-up.header").assertIsEnabled().assertHasClickAction().performClick()
                        compose.waitUntil(10000){vm.inventory.value.usedUpExpanded}
                        stage(p+"_USED_OPEN");open(fixture.used,"QA route used")
                        stage(p+"_USED_ALL");assertAll(2,listOf(fixture.usedOut,fixture.usedIn))
                        stage(p+"_USED_IN");choose(JournalMovementFilter.INBOUND,listOf(fixture.usedIn),2)
                        stage(p+"_USED_EMPTY");choose(JournalMovementFilter.ADJUSTMENT,emptyList(),2)
                        stage(p+"_USED_CLOSE");close();stable(lang)
                        stage(p+"_USED_COLLAPSE");reachInventory("used-up.header").assertIsEnabled().assertHasClickAction().performClick()
                        compose.waitUntil(10000){!vm.inventory.value.usedUpExpanded}
                        stage(p+"_REOPEN");open(fixture.active,"QA route active")
                        assertAll(3,listOf(fixture.activeAdjust,fixture.activeOut,fixture.activeIn));close()
                        stage(p+"_TYPED");stable(lang)
                    }
                }
            } finally {
                inst.runOnMainSync{I18n.set(Lang.EN)}
                stage("RESTORE_PROFILE");screen(standard)
            }
            stage("FINAL_TYPED")
            check(runBlocking(Dispatchers.IO){snapshot(db)}==before&&prefs.all==baselinePrefs&&
                updatePrefs.all.isEmpty()&&!updateFile.exists())
            stage("DONE")
        } finally {db.close()}
    }
}
