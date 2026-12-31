package cn.levanll.inventory.qa

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.database.Cursor
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.*
import cn.levanll.inventory.domain.ItemJournalObservation
import cn.levanll.inventory.domain.ItemJournalReader
import cn.levanll.inventory.domain.JournalKind
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.*
import cn.levanll.inventory.ui.theme.InventoryTheme
import kotlinx.coroutines.*
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

/** Actual dialog, reader and owner/controller, hosted debug synthetic fixture only.
 * This is not the production InventoryScreen entry path or a real user database. */
class JournalFilterResponsiveActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private data class Profile(val width:Int,val height:Int,val scale:Float)
    private val profiles=listOf(Profile(400,800,1f),Profile(400,800,2f),
        Profile(320,640,1f),Profile(320,640,2f),Profile(240,400,1f),Profile(240,400,2f))
    private data class Fixture(val primary:Long,val inboundOnly:Long,val noRecords:Long,val used:Long,
        val newest:List<Pair<Long,JournalKind>>,val inboundRecord:Long,val usedRecord:Long,
        val inventory:InventoryUiState)
    private data class Cell(val kind:Int,val value:Any?)
    private data class Snapshot(val tables:List<List<List<Cell>>>)

    private fun stage(name:String)=inst.sendStatus(2,Bundle().apply{putString("qa_journal_filter_stage",name)})
    private fun localized(zh:String,en:String)=if(I18n.lang==Lang.ZH)zh else en
    private fun node(tag:String)=compose.onNodeWithTag(tag)
    private fun historyList()=node("item-journal.list")
    private fun reach(tag:String):SemanticsNodeInteraction {
        historyList().performScrollToNode(hasTestTag(tag))
        return node(tag).performScrollTo().assertIsDisplayed()
    }
    private fun fit(a:Rect,b:Rect)=a.left>=b.left-1f&&a.top>=b.top-1f&&a.right<=b.right+1f&&a.bottom<=b.bottom+1f
    private fun same(a:Rect,b:Rect)=abs(a.left-b.left)<=1f&&abs(a.top-b.top)<=1f&&abs(a.right-b.right)<=1f&&abs(a.bottom-b.bottom)<=1f
    private fun finite(r:Rect)=listOf(r.left,r.top,r.right,r.bottom).all{it.isFinite()}&&r.width>0f&&r.height>0f

    private fun shell(command:String) {
        // Fixed owned-emulator display/font setup only. No arbitrary commands or data.
        check(command=="wm size 1080x1920" || profiles.any{command=="wm size ${it.width}x${it.height}"} ||
            command in setOf("settings put system font_scale 1.0","settings put system font_scale 2.0"))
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

    private suspend fun seed(db:AppDatabase):Fixture {
        val at=1760000000000L
        return db.withTransaction {
            val cat=db.categoryDao().insert(CategoryEntity(name="Synthetic category",createdAt=at))
            db.categoryDao().insertRule(CategoryRuleEntity(token="synthetic",categoryId=cat,updatedAt=at))
            db.categoryDao().insertMemo(FormMemoEntity("qa", "synthetic",at))
            db.barcodeDao().insert(BarcodeMemoEntity(barcode="QA0001",name="Synthetic QA",categoryId=cat,updatedAt=at))
            suspend fun item(label:String,quantity:Double)=db.itemDao().insert(
                ItemEntity(name=label,spec="Synthetic spec",unit="件",barcode="QA0001",categoryId=cat,
                    quantity=quantity,createdAt=at,updatedAt=at))
            val a=item("QA journal mixed",3.0)
            val b=item("QA journal inbound only",1.0)
            val c=item("QA journal no records",1.0)
            val d=item("QA journal used up",0.0)
            val ordered=ArrayList<Pair<Long,JournalKind>>()
            repeat(51){i->
                val k=listOf(JournalKind.IN,JournalKind.OUT,JournalKind.ADJUST,JournalKind.UNKNOWN)[i%4]
                val type=when(k){JournalKind.IN->RecType.IN;JournalKind.OUT->RecType.OUT
                    JournalKind.ADJUST->RecType.ADJUST;JournalKind.UNKNOWN->"QA_UNKNOWN"}
                val reason=if(k==JournalKind.ADJUST)"COUNT" else if(k==JournalKind.OUT)"REVERT" else "MANUAL"
                val id=db.recordDao().insert(StockRecordEntity(itemId=a,type=type,delta=if(k==JournalKind.OUT)-1.0 else 1.0,
                    beforeQty=3.0,afterQty=if(k==JournalKind.OUT)2.0 else 4.0,reason=reason,
                    note="Synthetic record",revertedBy=if(i>0 && k==JournalKind.OUT)ordered.first().first else null,
                    createdAt=at+i))
                ordered.add(id to k)
            }
            val br=db.recordDao().insert(StockRecordEntity(itemId=b,type=RecType.IN,delta=1.0,beforeQty=0.0,afterQty=1.0,reason="MANUAL",createdAt=at))
            val dr=db.recordDao().insert(StockRecordEntity(itemId=d,type=RecType.OUT,delta=-1.0,beforeQty=1.0,afterQty=0.0,reason="MANUAL",createdAt=at))
            val active=db.itemDao().search("",null,0,listOf(-1L),at,100,0)
            val used=db.itemDao().listUsedUp("",null,0,listOf(-1L),at)
            check(active.map{it.id}.toSet()==setOf(a,b,c)&&used.map{it.id}==listOf(d))
            Fixture(a,b,c,d,ordered.asReversed().take(50).toList(),br,dr,
                InventoryUiState(items=active,usedUp=used,usedUpExpanded=true,loading=false,
                    visibleRowsScope=InventoryFilterScope("",null)))
        }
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
    @Test fun actualJournalCurrentWindowFilter() {
        stage("ADMISSION")
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator")=="true"&&
            Build.VERSION.SDK_INT==34&&Build.HARDWARE=="ranchu"&&Build.MODEL=="sdk_gphone64_x86_64"&&
            Build.FINGERPRINT=="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys"&&
            ctx.packageName=="cn.levanll.inventory"&&(ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)!=0&&
            !ctx.getDatabasePath("inventory.db").exists())
        val prefs=ctx.getSharedPreferences("i18n",Context.MODE_PRIVATE)
        check(prefs.edit().putString("lang","en").putString("qa_marker","synthetic").commit())
        inst.runOnMainSync{I18n.init(ctx);I18n.set(Lang.EN)}
        val beforePrefs=prefs.all.toMap()
        val db=Room.inMemoryDatabaseBuilder(ctx,AppDatabase::class.java).build()
        try {
            stage("FIXTURE")
            val fixture=runBlocking(Dispatchers.IO){seed(db)}
            val reader=ItemJournalReader(db)
            stage("SNAPSHOT")
            val before=runBlocking(Dispatchers.IO){snapshot(db)}
            try {
                profiles.forEachIndexed{index,p->
                    val pr="P${index+1}"
                    stage(pr+"_SETUP")
                    screen(p)
                    ActivityScenario.launch(JournalFilterQaActivity::class.java).use{ scenario ->
                        lateinit var controller:ItemJournalUiController
                        lateinit var scope:CoroutineScope
                        lateinit var observer:LifecycleEventObserver
                        val epoch=mutableStateOf<Any?>(null)
                        scenario.onActivity{activity->
                            actualActivityProfile(activity,p)
                            scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
                            controller=ItemJournalUiController(scope,{id->reader.observe(id)},{fixture.inventory},
                                {activity.lifecycle.currentState==Lifecycle.State.RESUMED})
                            controller.attach()
                            observer=LifecycleEventObserver { _, event ->
                                when(event){
                                    Lifecycle.Event.ON_RESUME->epoch.value=controller.resume()
                                    Lifecycle.Event.ON_PAUSE->{epoch.value=null;controller.pause()}
                                    else->Unit
                                }
                            }
                            activity.lifecycle.addObserver(observer)
                            activity.setContent {
                                InventoryTheme {
                                    val current=controller.state.collectAsState().value
                                    val liveEpoch=epoch.value
                                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())){
                                        listOf(JournalRowSource.ACTIVE to fixture.inventory.items,
                                            JournalRowSource.USED_UP to fixture.inventory.usedUp).forEach{(source,rows)->
                                            rows.forEach{row->
                                                val entry=journalEntryForRenderedRow(fixture.inventory,row,source,liveEpoch)
                                                ItemJournalEntryButton(row,entry!=null&&current===ItemJournalUiState.Closed){
                                                    entry?.let{controller.open(it)}
                                                }
                                            }
                                        }
                                    }
                                    if(current is ItemJournalUiState.Owned&&controller.isRenderable(current)){
                                        ItemJournalDialog(current,controller::reread,controller::close)
                                    }
                                }
                            }
                        }
                        try {
                            stage(pr+"_CONFIG")
                            compose.waitUntil(10000){epoch.value!=null}
                            fun ready(id:Long):ItemJournalUiState.Terminal {
                                compose.waitUntil(10000){
                                    val s=controller.state.value
                                    s is ItemJournalUiState.Terminal&&s.request.itemId==id&&s.result is ItemJournalObservation.Ready
                                }
                                compose.waitForIdle()
                                return controller.state.value as ItemJournalUiState.Terminal
                            }
                            fun open(id:Long):ItemJournalUiState.Terminal {
                                node("item-journal.open.$id").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
                                val terminal=ready(id)
                                val dialog=node("item-journal.dialog").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                                check(finite(dialog)&&dialog.width<=p.width+1f&&dialog.height<=p.height+1f)
                                return terminal
                            }
                            fun close(){
                                node("item-journal.close").assertIsDisplayed().performClick()
                                compose.waitUntil(10000){controller.isClosed()}
                            }
                            fun count(shown:Int,total:Int){
                                reach("item-journal.filter.count").assertTextEquals(localized(
                                    "显示 $shown / $total 条本次读取的流水","Showing $shown of $total records from this read"))
                            }
                            fun chip(filter:JournalMovementFilter)=reach("item-journal.filter.${filter.tag}")
                            fun label(filter:JournalMovementFilter)=when(filter){
                                JournalMovementFilter.ALL->localized("全部","All")
                                JournalMovementFilter.INBOUND->localized("入库","Inbound")
                                JournalMovementFilter.OUTBOUND->localized("出库","Outbound")
                                JournalMovementFilter.ADJUSTMENT->localized("调整","Adjustment")
                                JournalMovementFilter.UNKNOWN->localized("未知","Unknown")
                            }
                            fun choose(filter:JournalMovementFilter,expected:List<Long>,total:Int){
                                val c=chip(filter)
                                c.assertTextEquals(label(filter)).assertIsEnabled().assertHasClickAction()
                                val n=c.fetchSemanticsNode()
                                check(n.config[SemanticsProperties.Role]==Role.Checkbox)
                                val outer=historyList().fetchSemanticsNode().boundsInRoot
                                val visual=n.boundsInRoot;val touch=n.touchBoundsInRoot
                                val full=Rect(n.positionInRoot.x,n.positionInRoot.y,
                                    n.positionInRoot.x+n.size.width,n.positionInRoot.y+n.size.height)
                                check(finite(visual)&&finite(touch)&&finite(outer)&&same(visual,full)&&fit(visual,outer)&&fit(touch,outer))
                                check(visual.width>=47f&&visual.height>=47f&&touch.width>=47f&&touch.height>=47f)
                                JournalMovementFilter.entries.filter{it!=filter}.forEach{peer->
                                    compose.onAllNodesWithTag("item-journal.filter.${peer.tag}").fetchSemanticsNodes().forEach{other->
                                        val b=other.touchBoundsInRoot
                                        if(finite(b))check(touch.right<=b.left+1f||touch.left>=b.right-1f||
                                            touch.bottom<=b.top+1f||touch.top>=b.bottom-1f)
                                    }
                                }
                                c.performClick()
                                chip(filter).assertIsSelected()
                                count(expected.size,total)
                                if(expected.isNotEmpty()){
                                    reach("item-journal.record.${expected.first()}")
                                    if(expected.size>1)reach("item-journal.record.${expected.last()}")
                                }
                            }
                            fun assertAll(total:Int){
                                val all=chip(JournalMovementFilter.ALL).assertTextEquals(label(JournalMovementFilter.ALL)).assertIsSelected()
                                check(all.fetchSemanticsNode().config[SemanticsProperties.Role]==Role.Checkbox)
                                count(total,total)
                            }
                            for(lang in listOf(Lang.ZH,Lang.EN)){
                                val prefix=pr+"_"+lang.name
                                stage(prefix+"_ENTRY")
                                compose.runOnIdle{I18n.set(lang)}
                                compose.waitForIdle()
                                check(I18n.lang==lang&&prefs.all["lang"]==lang.code)
                                val primary=open(fixture.primary)
                                val observed=(primary.result as ItemJournalObservation.Ready).window
                                check(observed.hasOlderMatchingRecordObserved&&observed.rows.map{it.id to it.kind}==fixture.newest)
                                reach("item-journal.older").assertTextEquals(localized("本次读取发现更早记录，未显示。","Older records found in this read, not shown."))
                                assertAll(50)
                                for(filter in JournalMovementFilter.entries){
                                    stage(prefix+"_"+filter.name)
                                    val wanted=fixture.newest.filter{filter.kind==null||it.second==filter.kind}.map{it.first}
                                    choose(filter,wanted,50)
                                }
                                stage(prefix+"_RESET")
                                node("item-journal.reread").assertIsDisplayed().performClick()
                                val renewed=ready(fixture.primary)
                                check(renewed.request!==primary.request)
                                assertAll(50)
                                if(index==0){
                                    stage(prefix+"_STALE")
                                    // Old product selection-owner callback is covered by the exact
                                    // JVM test. Compose semantics wrappers reference a live node,
                                    // not an immutable snapshot of the old product callback.
                                    stage(prefix+"_STALE_CLOSE")
                                    compose.runOnIdle{controller.close(primary.request)}
                                    stage(prefix+"_STALE_CLOSE_OWNER")
                                    check(controller.state.value===renewed)
                                    stage(prefix+"_STALE_REREAD")
                                    compose.runOnIdle{controller.reread(primary)}
                                    stage(prefix+"_STALE_REREAD_OWNER")
                                    check(controller.state.value===renewed)
                                    stage(prefix+"_STALE_ALL")
                                    assertAll(50)
                                    stage(prefix+"_BACKGROUND")
                                    choose(JournalMovementFilter.ADJUSTMENT,fixture.newest.filter{it.second==JournalKind.ADJUST}.map{it.first},50)
                                    scenario.moveToState(Lifecycle.State.STARTED)
                                    compose.waitUntil(10000){controller.isClosed()}
                                    scenario.moveToState(Lifecycle.State.RESUMED)
                                    compose.waitUntil(10000){epoch.value!=null}
                                    open(fixture.primary)
                                    assertAll(50)
                                }
                                close()
                                stage(prefix+"_EMPTY")
                                open(fixture.inboundOnly)
                                assertAll(1)
                                reach("item-journal.record.${fixture.inboundRecord}")
                                choose(JournalMovementFilter.OUTBOUND,emptyList(),1)
                                reach("item-journal.filter.empty").assertTextEquals(localized(
                                    "本次读取的流水中没有符合筛选的记录；更早记录可能未读取。",
                                    "No matching records in this read; older records may not have been loaded."))
                                node("item-journal.empty").assertDoesNotExist()
                                close()
                                open(fixture.noRecords)
                                assertAll(0)
                                reach("item-journal.empty").assertIsDisplayed()
                                node("item-journal.filter.empty").assertDoesNotExist()
                                close()
                                stage(prefix+"_USEDUP")
                                open(fixture.used);assertAll(1)
                                choose(JournalMovementFilter.OUTBOUND,listOf(fixture.usedRecord),1)
                                close()
                                stage(prefix+"_STABLE")
                                check(runBlocking(Dispatchers.IO){snapshot(db)}==before)
                                check(prefs.all==(beforePrefs+("lang" to lang.code))&&
                                    !ctx.getDatabasePath("inventory.db").exists())
                            }
                        } finally {
                            scenario.onActivity{activity->
                                activity.lifecycle.removeObserver(observer)
                                controller.dispose()
                                scope.cancel()
                            }
                        }
                    }
                }
            } finally {
                inst.runOnMainSync{I18n.set(Lang.EN)}
                stage("RESTORE_PROFILE")
                screen(Profile(1080,1920,1f))
            }
            stage("FINAL_TYPED")
            check(runBlocking(Dispatchers.IO){snapshot(db)}==before&&prefs.all==beforePrefs&&
                !ctx.getDatabasePath("inventory.db").exists())
            stage("DONE")
        } finally { db.close() }
    }
}
