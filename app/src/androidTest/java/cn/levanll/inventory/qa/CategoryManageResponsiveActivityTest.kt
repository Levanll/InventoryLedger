package cn.levanll.inventory.qa

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.database.Cursor
import android.graphics.Point
import android.graphics.Rect as PixelRect
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.dao.CategoryPick
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.db.SeedData
import cn.levanll.inventory.data.entity.*
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.CategoryService
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.CategoryNames
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.*
import cn.levanll.inventory.ui.theme.InventoryTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** Actual CategoryManageScreen and MainViewModel on an owned offline API34
 * debug-only synthetic fixture. Exact offers/cancels only: never save, confirm
 * delete, migrate, change stock, contact providers or run a production updater. */
class CategoryManageResponsiveActivityTest {
    @get:Rule val compose=createEmptyComposeRule()
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val ctx get()=inst.targetContext
    private data class Profile(val width:Int,val height:Int,val scale:Float)
    private val standard=Profile(1080,1920,1f)
    private val profiles=listOf(Profile(400,800,1f),Profile(600,800,1f),Profile(320,640,2f),
        Profile(240,400,1f),Profile(240,400,2f))
    private data class Fixture(val rows:List<CategoryPick>,val item:Long,val firstPeer:Long,
        val secondPeer:Long,val shortRoot:Long,val longRoot:Long)
    private data class Cell(val kind:Int,val value:Any?)
    private data class Snapshot(val tables:List<List<List<Cell>>>)
    private fun stage(name:String)=inst.sendStatus(2,Bundle().apply{putString("qa_category_manage_stage",name)})
    private fun reportSetupLanguageFailure(phase:String,owner:String)=inst.sendStatus(2,Bundle().apply{
        putString("qa_category_manage_diagnostic_failure",phase+"|"+owner)
    })
    private fun localized(zh:String,en:String)=if(I18n.lang==Lang.ZH)zh else en
    private fun node(tag:String,raw:Boolean=false)=compose.onNodeWithTag(tag,useUnmergedTree=raw)
    private fun list()=node("category-manage.list")
    private fun finite(r:Rect)=listOf(r.left,r.top,r.right,r.bottom).all{it.isFinite()}&&r.width>0f&&r.height>0f
    private fun fit(a:Rect,b:Rect)=finite(a)&&finite(b)&&a.left>=b.left-1f&&a.top>=b.top-1f&&
        a.right<=b.right+1f&&a.bottom<=b.bottom+1f
    private fun same(a:Rect,b:Rect)=abs(a.left-b.left)<=1f&&abs(a.top-b.top)<=1f&&abs(a.right-b.right)<=1f&&abs(a.bottom-b.bottom)<=1f
    private fun full(n:SemanticsNode)=Rect(n.positionInRoot.x,n.positionInRoot.y,
        n.positionInRoot.x+n.size.width,n.positionInRoot.y+n.size.height)
    private fun relative(a:Rect,n:SemanticsNode)=Rect(a.left-n.positionInRoot.x,a.top-n.positionInRoot.y,
        a.right-n.positionInRoot.x,a.bottom-n.positionInRoot.y)
    private fun separated(a:Rect,b:Rect)=a.right<=b.left+1f||b.right<=a.left+1f||
        a.bottom<=b.top+1f||b.bottom<=a.top+1f
    private fun viewport()=compose.onRoot().fetchSemanticsNode().boundsInRoot
    private fun button(n:SemanticsNode,outer:Rect) {
        val visual=n.boundsInRoot
        val touch=n.touchBoundsInRoot
        check(n.config[SemanticsProperties.Role]==Role.Button&&n.config.contains(SemanticsActions.OnClick))
        check(same(visual,full(n))&&fit(visual,outer)&&fit(touch,outer)&&
            visual.width>=47f&&visual.height>=47f&&touch.width>=47f&&touch.height>=47f)
    }
    private fun textLayout(n:SemanticsNodeInteraction,expected:String,outer:Rect,p:Profile) {
        val raw=n.assertIsDisplayed().fetchSemanticsNode()
        check(same(raw.boundsInRoot,full(raw))&&fit(raw.boundsInRoot,outer))
        val results=mutableListOf<TextLayoutResult>()
        n.performSemanticsAction(SemanticsActions.GetTextLayoutResult){check(it(results))}
        check(results.size==1)
        val result=results.single()
        check(result.layoutInput.density.density==1f&&result.layoutInput.density.fontScale==p.scale)
        check(result.layoutInput.text.text==expected&&!result.hasVisualOverflow&&
            !result.didOverflowWidth&&!result.didOverflowHeight&&result.lineCount>0)
        check(result.getLineStart(0)==0&&
            result.getLineEnd(result.lineCount-1,visibleEnd=false)==expected.length)
        for(line in 0 until result.lineCount)check(!result.isLineEllipsized(line))
    }

    private fun shell(command:String) {
        check(command=="wm size 1080x1920" || profiles.any{command=="wm size ${it.width}x${it.height}"} ||
            command in setOf("settings put system font_scale 1.0","settings put system font_scale 2.0"))
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(command)).use { input ->
            check(input.read()==-1)
        }
    }
    // Diagnostic marks are local finite labels only. An observer for each
    // entered setup/language stage records the same short-circuit checks
    // in order; no extra device command, getter, wait or data read.
    private fun setupPredicate(mark:((String)->Unit)?,label:String,predicate:()->Boolean):Boolean {
        mark?.invoke(label)
        return predicate()
    }

    @Suppress("DEPRECATION")
    private fun physicalProfile(p:Profile,mark:((String)->Unit)?=null):Boolean {
        mark?.invoke("DISPLAY_LOOKUP")
        val display=checkNotNull(checkNotNull(ctx.getSystemService(DisplayManager::class.java))
            .getDisplay(Display.DEFAULT_DISPLAY))
        val size=Point()
        mark?.invoke("REAL_SIZE_READ")
        display.getRealSize(size)
        mark?.invoke("WINDOW_CONTEXT")
        val displayContext=ctx.createDisplayContext(display)
        val windowContext=displayContext.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION,null)
        mark?.invoke("MAXIMUM_READ")
        val maximum=checkNotNull(windowContext.getSystemService(WindowManager::class.java)).maximumWindowMetrics
        mark?.invoke("BOUNDS_READ")
        val b=maximum.bounds
        return setupPredicate(mark,"DISPLAY_ID"){display.displayId==Display.DEFAULT_DISPLAY}&&
            setupPredicate(mark,"REAL_WIDTH"){size.x==p.width}&&
            setupPredicate(mark,"REAL_HEIGHT"){size.y==p.height}&&
            setupPredicate(mark,"BOUNDS_WIDTH"){b.width()==p.width}&&
            setupPredicate(mark,"BOUNDS_HEIGHT"){b.height()==p.height}&&
            setupPredicate(mark,"MAX_DENSITY"){maximum.density==1f}&&
            setupPredicate(mark,"PORTRAIT_SIZE"){p.width<p.height}
    }

    private fun actualActivityProfile(activity:CategoryManageQaActivity,p:Profile,mark:((String)->Unit)?=null):PixelRect {
        mark?.invoke("ACT_CONFIG_READ")
        val config=activity.resources.configuration
        check(setupPredicate(mark,"ACT_CONFIG_WIDTH"){abs(config.screenWidthDp-p.width)<=1}&&
            setupPredicate(mark,"ACT_CONFIG_DENSITY"){config.densityDpi==160}&&
            setupPredicate(mark,"ACT_CONFIG_FONT"){config.fontScale==p.scale}&&
            setupPredicate(mark,"ACT_CONFIG_ORIENTATION"){config.orientation==Configuration.ORIENTATION_PORTRAIT}&&
            physicalProfile(p,mark?.let{report->{label:String->report("ACT_PHYSICAL_"+label)}}))
        check(setupPredicate(mark,"ACT_NOT_MULTI_WINDOW"){!activity.isInMultiWindowMode}&&
            setupPredicate(mark,"ACT_NOT_PIP"){!activity.isInPictureInPictureMode}&&
            setupPredicate(mark,"ACT_DISPLAY_ID"){activity.display?.displayId==Display.DEFAULT_DISPLAY})
        mark?.invoke("ACT_MAXIMUM_READ")
        val maximum=activity.windowManager.maximumWindowMetrics
        mark?.invoke("ACT_CURRENT_READ")
        val current=activity.windowManager.currentWindowMetrics
        mark?.invoke("ACT_CURRENT_BOUNDS_READ")
        val b=current.bounds
        check(setupPredicate(mark,"ACT_MAXIMUM_EQUALS_CURRENT"){maximum.bounds==b}&&
            setupPredicate(mark,"ACT_WINDOW_WIDTH"){b.width()==p.width}&&
            setupPredicate(mark,"ACT_WINDOW_HEIGHT"){b.height()==p.height}&&
            setupPredicate(mark,"ACT_WINDOW_PORTRAIT"){b.width()<b.height()}&&
            setupPredicate(mark,"ACT_MAX_DENSITY"){maximum.density==1f}&&
            setupPredicate(mark,"ACT_CURRENT_DENSITY"){current.density==1f})
        // API34 window bounds include decoration areas; Configuration height can exclude bars.
        mark?.invoke("ACT_INSETS_READ")
        val inset=current.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        check(setupPredicate(mark,"ACT_INSET_LEFT"){inset.left>=0}&&
            setupPredicate(mark,"ACT_INSET_TOP"){inset.top>=0}&&
            setupPredicate(mark,"ACT_INSET_RIGHT"){inset.right>=0}&&
            setupPredicate(mark,"ACT_INSET_BOTTOM"){inset.bottom>=0}&&
            setupPredicate(mark,"ACT_INSET_AVAILABLE_WIDTH"){b.width()-inset.left-inset.right>0}&&
            setupPredicate(mark,"ACT_INSET_AVAILABLE_HEIGHT"){b.height()-inset.top-inset.bottom>0})
        // Configuration height uses stable resource bounds (API34 parent
        // constraints); independently fetched live WindowInsets do not define
        // its lower bound. Require a positive bounded qualifier here, then
        // prove the mounted view's exact usable viewport in LANGUAGE.
        check(setupPredicate(mark,"ACT_CONFIG_HEIGHT"){config.screenHeightDp in 1..(b.height()+1)})
        return PixelRect(b)
    }

    private fun exactViewFrame(v:View):PixelRect {
        check(v.isAttachedToWindow&&v.isLaidOut&&v.isShown&&v.width>0&&v.height>0)
        val location=IntArray(2)
        v.getLocationOnScreen(location)
        return PixelRect(location[0],location[1],location[0]+v.width,location[1]+v.height)
    }

    private fun mountedViewport(activity:CategoryManageQaActivity,b:PixelRect,mark:(String)->Unit):IntSize {
        // WindowMetrics and getLocationOnScreen are both display coordinates
        // here (exact default display, full-screen non-PIP/non-multiwindow).
        mark("LANG_VIEW_DECOR")
        val decor=activity.window.decorView
        check(exactViewFrame(decor)==b)
        mark("LANG_VIEW_ROOT_INSETS")
        val rootInsets=checkNotNull(decor.rootWindowInsets)
        mark("LANG_VIEW_NO_IME")
        check(!rootInsets.isVisible(WindowInsets.Type.ime()))
        mark("LANG_VIEW_SAFE_FRAME")
        val types=WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        val visible=rootInsets.getInsets(types)
        val reserved=rootInsets.getInsetsIgnoringVisibility(types)
        fun safe(i:android.graphics.Insets):PixelRect {
            check(i.left>=0&&i.top>=0&&i.right>=0&&i.bottom>=0)
            check(i.left+i.right<b.width()&&i.top+i.bottom<b.height())
            return PixelRect(b.left+i.left,b.top+i.top,b.right-i.right,b.bottom-i.bottom)
        }
        val visibleSafe=safe(visible)
        val reservedSafe=safe(reserved)
        check(visibleSafe.contains(reservedSafe))
        // Default NoActionBar PhoneWindow decor fits system windows.
        // Content must occupy exactly the dispatched visible or reserved
        // safe frame (transient bars may retain their reservation).
        mark("LANG_VIEW_CONTENT")
        val content=checkNotNull(activity.findViewById<ViewGroup>(android.R.id.content))
        val contentFrame=exactViewFrame(content)
        check((contentFrame==visibleSafe||contentFrame==reservedSafe)&&visibleSafe.contains(contentFrame))
        mark("LANG_VIEW_COMPOSE")
        check(content.childCount==1)
        val composeView=content.getChildAt(0)
        check(composeView is ComposeView&&exactViewFrame(composeView)==contentFrame)
        return IntSize(contentFrame.width(),contentFrame.height())
    }

    private fun screen(p:Profile,mark:((String)->Unit)?=null) {
        mark?.invoke("SCREEN_SIZE_COMMAND")
        shell("wm size ${p.width}x${p.height}")
        mark?.invoke("SCREEN_FONT_COMMAND")
        shell("settings put system font_scale ${p.scale}")
        mark?.invoke("SCREEN_DEADLINE")
        val deadline=SystemClock.elapsedRealtime()+10000
        do {
            mark?.invoke("SCREEN_CONFIG_READ")
            val c=ctx.resources.configuration
            if(setupPredicate(mark,"SCREEN_CONFIG_WIDTH"){abs(c.screenWidthDp-p.width)<=1}&&
                setupPredicate(mark,"SCREEN_CONFIG_DENSITY"){c.densityDpi==160}&&
                setupPredicate(mark,"SCREEN_CONFIG_FONT"){c.fontScale==p.scale}&&
                setupPredicate(mark,"SCREEN_CONFIG_ORIENTATION"){c.orientation==Configuration.ORIENTATION_PORTRAIT}&&
                physicalProfile(p,mark?.let{report->{label:String->report("SCREEN_PHYSICAL_"+label)}}))return
            SystemClock.sleep(100)
        } while(SystemClock.elapsedRealtime()<deadline)
        error("QA profile not admitted")
    }

    private suspend fun seed(db:AppDatabase,at:Long):Fixture {
        db.withTransaction {
            val sql=db.openHelper.readableDatabase
            for(table in listOf("category","category_rule","item","stock_record","form_memo","barcode_memo")){
                sql.query("SELECT COUNT(*) FROM $table").use{q->check(q.moveToFirst()&&q.getLong(0)==0L)}
            }
        }
        val service=CategoryService(db)
        val longZh="甲乙丙丁戊己庚辛壬癸甲乙丙丁戊己庚辛壬癸"
        val longEn="LongCategoryNameABCD"
        val deepName="一二三四五六七八九十一二三四五六七八九十"
        val duplicate="DuplicateLeafName"
        check(longZh.length==20&&longEn.length==20&&deepName.length==20)
        val rootA=service.create(null,longZh)
        val childA=service.create(rootA,duplicate)
        val deep=service.create(childA,deepName)
        val rootB=service.create(null,longEn)
        val childB=service.create(rootB,duplicate)
        val short=service.create(null,"QA short")
        val rows=service.listForPick()
        check(rows.map{it.id}==listOf(rootA,childA,deep,rootB,childB,short)&&
            rows.map{it.depth}==listOf(1,2,3,1,2,1)&&
            rows.map{it.parentId}==listOf(null,rootA,childA,null,rootB,null)&&
            rows.map{it.pathName}==listOf(longZh,"$longZh / $duplicate","$longZh / $duplicate / $deepName",
                longEn,"$longEn / $duplicate","QA short"))
        val item=db.withTransaction {
            db.categoryDao().insertRule(CategoryRuleEntity(token="qa",categoryId=childB,updatedAt=at))
            db.categoryDao().insertMemo(FormMemoEntity(SeedData.KEY_SEED_VERSION,SeedData.SEED_VERSION.toString(),at))
            db.categoryDao().insertMemo(FormMemoEntity("qa_category","synthetic",at))
            db.barcodeDao().insert(BarcodeMemoEntity(barcode="QA0001",name="QA synthetic",categoryId=childB,updatedAt=at))
            val id=db.itemDao().insert(ItemEntity(name="QA category item",spec="occupied fixture",unit="件",
                barcode="QA0001",categoryId=childB,quantity=3.0,createdAt=at,updatedAt=at))
            db.recordDao().insert(StockRecordEntity(itemId=id,type=RecType.IN,delta=3.0,beforeQty=0.0,afterQty=3.0,
                reason="MANUAL",note="QA category fixture",createdAt=at+1))
            id
        }
        return Fixture(rows,item,childA,childB,short,rootA)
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


    private data class ControlGeometry(val visual:Rect,val touch:Rect,val cardSize:IntSize)

    @OptIn(ExperimentalTestApi::class)
    @Test fun actualCategoryManagementResponsiveOffersCancelWithoutWrites() {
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
        var seenInline=false
        var seenWrapped=false
        try {
            stage("FIXTURE")
            val fixture=runBlocking(Dispatchers.IO){seed(db,1760000000000L)}
            stage("SNAPSHOT")
            val before=runBlocking(Dispatchers.IO){snapshot(db)}
            check(before.tables[0].size==6&&before.tables[1].size==1&&before.tables[2].size==1&&
                ctx.getDatabasePath("inventory.db").exists())
            try {
                for((profileIndex,profile) in profiles.withIndex()){
                    val pp="P${profileIndex+1}"
                    stage(pp+"_SETUP")
                    val setupPhase=java.util.concurrent.atomic.AtomicReference("SCREEN_ENTER")
                    val setupMark:((String)->Unit)={label:String->setupPhase.set(label)}
                    var setupComplete=false
                    try {
                    screen(profile,setupMark)
                    setupMark?.invoke("ACTIVITY_LAUNCH")
                    ActivityScenario.launch(CategoryManageQaActivity::class.java).use{scenario->
                        lateinit var vm:MainViewModel
                        var closeCount=0
                        var mountedOwner:java.lang.ref.WeakReference<CategoryManageQaActivity>?=null
                        setupMark.invoke("ACTIVITY_ON_ACTIVITY")
                        scenario.onActivity{activity->
                            actualActivityProfile(activity,profile,setupMark)
                            setupMark?.invoke("ACTIVITY_VIEWMODEL")
                            vm=ViewModelProvider(activity)[MainViewModel::class.java]
                            setupMark?.invoke("ACTIVITY_SET_CONTENT")
                            activity.setContent {
                                InventoryTheme { CategoryManageScreen(vm,onClose={closeCount++}) }
                            }
                            setupMark.invoke("ACTIVITY_MOUNT_TOKEN")
                            mountedOwner=java.lang.ref.WeakReference(activity)
                        }
                        setupMark.invoke("ACTIVITY_BEFORE_LANGUAGE")
                        fun ready(mark:((String)->Unit)?=null) {
                            mark?.invoke("LANG_READY_WAIT")
                            compose.waitUntil(20000){
                                mark?.invoke("LANG_READY_INVENTORY_READ")
                                val inv=vm.inventory.value
                                mark?.invoke("LANG_READY_CATEGORY_READ")
                                val st=vm.catManage.value
                                mark?.invoke("LANG_READY_SETTINGS_READ")
                                val setting=vm.settings.value
                                setupPredicate(mark,"LANG_READY_CATS"){st.cats==fixture.rows}&&
                                    setupPredicate(mark,"LANG_READY_NOT_EDITING"){!st.editing}&&
                                    setupPredicate(mark,"LANG_READY_OWNS_VISIBLE_ROWS"){inv.ownsVisibleRows}&&
                                    setupPredicate(mark,"LANG_READY_NOT_LOADING"){!inv.loading}&&
                                    setupPredicate(mark,"LANG_READY_NO_FILTER_FAILURE"){!inv.filterLoadFailed}&&
                                    setupPredicate(mark,"LANG_READY_NO_EXPIRED_ROWS"){inv.expiredOnLaunch.isEmpty()}&&
                                    setupPredicate(mark,"LANG_READY_EXPIRY_RESOLVED"){inv.launchExpiryDecision==LaunchExpiryDecision.RESOLVED}&&
                                    setupPredicate(mark,"LANG_READY_ITEM_IDS"){inv.items.map{it.id}==listOf(fixture.item)}&&
                                    setupPredicate(mark,"LANG_READY_NO_USED_UP"){inv.usedUp.isEmpty()}&&
                                    setupPredicate(mark,"LANG_READY_CONSENT_LOADED"){setting.consentLoaded}&&
                                    setupPredicate(mark,"LANG_READY_CHANNEL_UNAVAILABLE"){!setting.updateChannelAvailable}&&
                                    setupPredicate(mark,"LANG_READY_NOT_CHECKING"){!setting.checking}
                            }
                            mark?.invoke("LANG_READY_IDLE")
                            compose.waitForIdle()
                            check(setupPredicate(mark,"LANG_READY_QUANTITY"){vm.inventory.value.items.single().quantity==3.0})
                        }
                        fun stable(lang:Lang,expectedClose:Int=0,mark:((String)->Unit)?=null){
                            ready(mark)
                            check(setupPredicate(mark,"LANG_NO_DIALOG"){compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()})
                            check(setupPredicate(mark,"LANG_TYPED_SNAPSHOT"){runBlocking(Dispatchers.IO){snapshot(db)}==before}&&
                                setupPredicate(mark,"LANG_PREFS"){prefs.all==(baselinePrefs+("lang" to lang.code))}&&
                                setupPredicate(mark,"LANG_UPDATE_PREFS"){updatePrefs.all.isEmpty()}&&
                                setupPredicate(mark,"LANG_UPDATE_FILE"){!updateFile.exists()}&&
                                setupPredicate(mark,"LANG_DATABASE_EXISTS"){ctx.getDatabasePath("inventory.db").exists()})
                            mark?.invoke("LANG_CLOSE_RUN_ON_IDLE")
                            compose.runOnIdle{check(setupPredicate(mark,"LANG_CLOSE_COUNT"){closeCount==expectedClose})}
                        }
                        fun rootAction():SemanticsNodeInteraction {
                            val tag="category-manage.add-root"
                            if(compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()){
                                list().performScrollToNode(hasTestTag(tag))
                            }
                            check(compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size==1)
                            val inList=compose.onAllNodes(hasTestTag(tag) and
                                hasAnyAncestor(hasTestTag("category-manage.list"))).fetchSemanticsNodes()
                            check(inList.size<=1)
                            val target=node(tag)
                            if(inList.isNotEmpty())target.performScrollTo()
                            target.assertIsDisplayed().assertIsEnabled().assertHasClickAction()
                            val outer=if(inList.isNotEmpty())list().fetchSemanticsNode().boundsInRoot else viewport()
                            button(target.fetchSemanticsNode(),outer)
                            val rootText=compose.onNode(hasText(localized("＋ 一级","+ Level 1")) and
                                hasAnyAncestor(hasTestTag(tag)),useUnmergedTree=true)
                            textLayout(rootText,localized("＋ 一级","+ Level 1"),outer,profile)
                            return target
                        }
                        fun cardTag(row:CategoryPick)="category-manage.card.${row.id}"
                        fun actionTag(row:CategoryPick,kind:String)="category-manage.$kind.${row.id}"
                        fun reach(row:CategoryPick,tag:String,raw:Boolean=false):SemanticsNodeInteraction {
                            list().performScrollToNode(hasTestTag(cardTag(row)))
                            return node(tag,raw).performScrollTo().assertIsDisplayed()
                        }
                        fun action(row:CategoryPick,kind:String):SemanticsNodeInteraction =
                            reach(row,actionTag(row,kind)).assertIsEnabled().assertHasClickAction()
                        fun verifyName(row:CategoryPick){
                            val name=CategoryNames.of(row.name)
                            val path=CategoryNames.ofPath(row.pathName)
                            check(name==row.name&&path==row.pathName)
                            val label=reach(row,actionTag(row,"name"),true)
                            val card=node(cardTag(row)).fetchSemanticsNode()
                            val raw=label.fetchSemanticsNode()
                            check(fit(raw.boundsInRoot,full(card)))
                            textLayout(label,name,list().fetchSemanticsNode().boundsInRoot,profile)
                        }
                        fun measure(row:CategoryPick,kind:String):ControlGeometry {
                            val target=action(row,kind)
                            val n=target.fetchSemanticsNode()
                            val card=node(cardTag(row)).fetchSemanticsNode()
                            val outer=list().fetchSemanticsNode().boundsInRoot
                            button(n,outer)
                            check(fit(n.boundsInRoot,full(card))&&fit(n.touchBoundsInRoot,full(card)))
                            val path=row.pathName
                            if(kind=="rename"){
                                check(n.config[SemanticsActions.OnClick].label==
                                    localized("重命名「$path」","Rename $path"))
                            }else{
                                val expected=if(kind=="add-child")
                                    localized("在「$path」下添加子分类","Add subcategory under $path")
                                else localized("删除「$path」","Delete $path")
                                check(n.config[SemanticsProperties.ContentDescription]==listOf(expected))
                            }
                            return ControlGeometry(relative(n.boundsInRoot,card),relative(n.touchBoundsInRoot,card),card.size)
                        }
                        fun mode(row:CategoryPick):String {
                            val rename=measure(row,"rename")
                            val others=if(row.depth<3)listOf(measure(row,"add-child"),measure(row,"delete"))
                            else{
                                // The exact depth-three card is composed by the
                                // preceding rename reach; absence is not an
                                // assertion against an arbitrary offscreen row.
                                check(node(cardTag(row)).fetchSemanticsNode().size==rename.cardSize&&
                                    compose.onAllNodesWithTag(actionTag(row,"add-child"),useUnmergedTree=true)
                                        .fetchSemanticsNodes().isEmpty())
                                listOf(measure(row,"delete"))
                            }
                            val all=listOf(rename)+others
                            check(all.all{it.cardSize==rename.cardSize})
                            for(i in all.indices)for(j in i+1 until all.size){
                                check(separated(all[i].visual,all[j].visual)&&separated(all[i].touch,all[j].touch))
                            }
                            val inline=others.all{it.visual.left>=rename.visual.right-1f}
                            val below=others.all{it.visual.top>=rename.visual.bottom-1f}
                            check(inline!=below)
                            if(inline)return "INLINE"
                            if(others.size==1)return "BELOW_SINGLE"
                            val first=others[0].visual
                            val last=others[1].visual
                            return when{
                                last.left>=first.right-1f->"BELOW_ROW"
                                last.top>=first.bottom-1f->"BELOW_STACK"
                                else->error("QA invalid action arrangement")
                            }
                        }
                        fun tap(target:SemanticsNodeInteraction){
                            target.performTouchInput{click(center)}
                        }
                        fun dialog():SemanticsNodeInteraction=compose.onNode(isDialog()).assertIsDisplayed()
                        fun waitDialog(){
                            compose.waitUntil(10000){compose.onAllNodes(isDialog()).fetchSemanticsNodes().size==1}
                        }
                        fun inside(text:String)=compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))
                        fun dialogTitle(expected:String){
                            val n=inside(expected).assertIsDisplayed().fetchSemanticsNode()
                            check(same(n.boundsInRoot,full(n))&&fit(n.boundsInRoot,dialog().fetchSemanticsNode().boundsInRoot))
                        }
                        fun cancel(lang:Lang,deleting:Boolean=false){
                            // Legacy Material3 TextButton visual min40 is distinct
                            // from the actual min48 touch target. Prove both current
                            // buttons are unclipped and safely separated, but invoke
                            // only the exact Cancel semantics callback, not a
                            // coordinate tap that could re-resolve after measurement.
                            val phase=java.util.concurrent.atomic.AtomicReference("CANCEL_ENTER")
                            val mark:(String)->Unit={label->phase.set(label)}
                            try {
                                mark("CANCEL_EDITING_OWNER")
                                check(vm.catManage.value.editing==!deleting)
                                mark("CANCEL_DIALOG")
                                val d=dialog().fetchSemanticsNode()
                                mark("CANCEL_DIALOG_UNIQUE")
                                check(compose.onAllNodes(isDialog()).fetchSemanticsNodes().single().id==d.id)
                                mark("CANCEL_SELECTOR")
                                val inDialog=hasAnyAncestor(SemanticsMatcher("exact current dialog"){it.id==d.id&&isDialog().matches(it)})
                                val role=SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Button)
                                val buttons=inDialog and role
                                val cancelLabel=localized("取消","Cancel")
                                val confirmLabel=if(deleting)localized("删除","Delete") else localized("保存","Save")
                                mark("CANCEL_SELECT_CANCEL")
                                val c=compose.onNode(buttons and hasText(cancelLabel)).assertIsDisplayed()
                                    .assertIsEnabled().assertHasClickAction()
                                mark("CANCEL_SELECT_PEER")
                                val p=compose.onNode(buttons and hasText(confirmLabel)).assertIsDisplayed()
                                    .assertIsEnabled().assertHasClickAction()
                                mark("CANCEL_ID")
                                val cancelId=c.fetchSemanticsNode().id
                                mark("CANCEL_PEER_ID")
                                val confirmId=p.fetchSemanticsNode().id
                                mark("CANCEL_PAIR_READ")
                                val pair=compose.onAllNodes(buttons).fetchSemanticsNodes()
                                mark("CANCEL_PAIR_EXACT")
                                check(cancelId!=confirmId&&pair.size==2&&pair.map{it.id}.toSet()==setOf(cancelId,confirmId))
                                val cn=pair.single{it.id==cancelId}
                                val pn=pair.single{it.id==confirmId}
                                mark("CANCEL_DIALOG_RECHECK")
                                check(compose.onAllNodes(isDialog()).fetchSemanticsNodes().single().id==d.id)
                                mark("CANCEL_DIALOG_BOUNDS")
                                val dialogBounds=d.boundsInRoot
                                fun exactButton(n:SemanticsNode,label:String):Boolean{
                                    return role.matches(n)&&n.config.contains(SemanticsProperties.Text)&&
                                        n.config[SemanticsProperties.Text].map{it.text}==listOf(label)&&
                                        !n.config.contains(SemanticsProperties.Disabled)&&
                                        n.config.contains(SemanticsActions.OnClick)&&
                                        n.config[SemanticsActions.OnClick].action!=null
                                }
                                fun modalBounds(n:SemanticsNode,outer:Rect,label:String):Pair<Rect,Rect>{
                                    mark(label+"_VISUAL_READ")
                                    val visual=n.boundsInRoot
                                    mark(label+"_TOUCH_READ")
                                    val touch=n.touchBoundsInRoot
                                    check(setupPredicate(mark,label+"_FINITE"){finite(visual)&&finite(touch)}&&
                                        setupPredicate(mark,label+"_UNCLIPPED"){same(visual,full(n))}&&
                                        setupPredicate(mark,label+"_VISUAL_FIT"){fit(visual,outer)}&&
                                        setupPredicate(mark,label+"_TOUCH_FIT"){fit(touch,outer)}&&
                                        setupPredicate(mark,label+"_TOUCH_MIN"){touch.width>=48f&&touch.height>=48f})
                                    return visual to touch
                                }
                                fun safeCenters(cv:Rect,ct:Rect,pt:Rect,label:String):Boolean{
                                    val x=cv.center.x
                                    val y=cv.center.y
                                    return setupPredicate(mark,label+"_DISJOINT"){
                                        ct.right<=pt.left||pt.right<=ct.left||ct.bottom<=pt.top||pt.bottom<=ct.top
                                    }&&setupPredicate(mark,label+"_INSIDE_CANCEL"){
                                        x>ct.left+1f&&x<ct.right-1f&&y>ct.top+1f&&y<ct.bottom-1f
                                    }&&setupPredicate(mark,label+"_OUTSIDE_PEER"){
                                        x<pt.left-1f||x>pt.right+1f||y<pt.top-1f||y>pt.bottom+1f
                                    }
                                }
                                check(setupPredicate(mark,"CANCEL_INITIAL_BUTTON"){exactButton(cn,cancelLabel)}&&
                                    setupPredicate(mark,"CANCEL_INITIAL_PEER"){exactButton(pn,confirmLabel)})
                                val (cv,ct)=modalBounds(cn,dialogBounds,"CANCEL_INITIAL_BUTTON")
                                val (pv,pt)=modalBounds(pn,dialogBounds,"CANCEL_INITIAL_PEER")
                                mark("CANCEL_INITIAL_CENTERS")
                                check(safeCenters(cv,ct,pt,"CANCEL_INITIAL_CENTERS"))
                                // performSemanticsAction freshly resolves its selector.
                                // Recheck the exact measured owner and its current two
                                // peers in that final matcher; do not enumerate via
                                // nested Compose queries or invoke the peer's action.
                                val exactCancel=SemanticsMatcher("exact measured current Cancel only"){candidate->
                                    if(candidate.id!=cancelId)return@SemanticsMatcher false
                                    // Only this exact candidate may set a diagnostic phase.
                                    mark("CANCEL_MATCHER_EXACT_BUTTON")
                                    if(!exactButton(candidate,cancelLabel))return@SemanticsMatcher false
                                    mark("CANCEL_MATCHER_ANCESTORS")
                                    val ancestors=generateSequence(candidate.parent){it.parent}.take(65).toList()
                                    if(ancestors.size>=65)return@SemanticsMatcher false
                                    mark("CANCEL_MATCHER_DIALOG")
                                    val dialogs=ancestors.filter{isDialog().matches(it)}
                                    if(dialogs.size!=1||dialogs.single().id!=d.id)
                                        return@SemanticsMatcher false
                                    val currentDialog=dialogs.single()
                                    mark("CANCEL_MATCHER_DIALOG_BOUNDS")
                                    if(currentDialog.boundsInRoot!=dialogBounds)return@SemanticsMatcher false
                                    mark("CANCEL_MATCHER_TRAVERSAL")
                                    val queue=ArrayDeque<SemanticsNode>()
                                    queue.add(currentDialog)
                                    val seen=mutableSetOf<Int>()
                                    val currentButtons=mutableListOf<SemanticsNode>()
                                    while(queue.isNotEmpty()){
                                        val n=queue.removeFirst()
                                        if(!seen.add(n.id)||seen.size>256||
                                            (n.id!=d.id&&isDialog().matches(n)))
                                            return@SemanticsMatcher false
                                        if(role.matches(n))currentButtons.add(n)
                                        val children=n.children
                                        if(children.size>256-seen.size-queue.size)
                                            return@SemanticsMatcher false
                                        queue.addAll(children)
                                    }
                                    mark("CANCEL_MATCHER_PAIR")
                                    if(currentButtons.size!=2||
                                        currentButtons.map{it.id}.toSet()!=setOf(cancelId,confirmId))
                                        return@SemanticsMatcher false
                                    val currentCancel=currentButtons.single{it.id==cancelId}
                                    val currentPeer=currentButtons.single{it.id==confirmId}
                                    if(!setupPredicate(mark,"CANCEL_MATCHER_BUTTON"){exactButton(currentCancel,cancelLabel)}||
                                        !setupPredicate(mark,"CANCEL_MATCHER_PEER"){exactButton(currentPeer,confirmLabel)})
                                        return@SemanticsMatcher false
                                    val (ccv,cct)=modalBounds(currentCancel,dialogBounds,"CANCEL_MATCHER_BUTTON")
                                    val (cpv,cpt)=modalBounds(currentPeer,dialogBounds,"CANCEL_MATCHER_PEER")
                                    val (actualVisual,actualTouch)=modalBounds(candidate,dialogBounds,"CANCEL_MATCHER_CANDIDATE")
                                    val accepted=setupPredicate(mark,"CANCEL_MATCHER_RECT_EQUALITY"){
                                        ccv==cv&&cct==ct&&cpv==pv&&cpt==pt&&actualVisual==cv&&actualTouch==ct
                                    }&&setupPredicate(mark,"CANCEL_MATCHER_CENTERS"){safeCenters(ccv,cct,cpt,"CANCEL_MATCHER_CENTERS")}
                                    if(accepted)mark("CANCEL_MATCHER_ACCEPTED")
                                    accepted
                                }
                                mark("CANCEL_MATCHER_RESOLVE")
                                compose.onNode(exactCancel).performSemanticsAction(SemanticsActions.OnClick){action->
                                    mark("CANCEL_ACTION_ENTER")
                                    val returned=action()
                                    mark(if(returned)"CANCEL_ACTION_RETURN_TRUE" else "CANCEL_ACTION_RETURN_FALSE")
                                    check(returned)
                                }
                                mark("CANCEL_DISMISS_WAIT")
                                compose.waitUntil(10000){setupPredicate(mark,"CANCEL_DISMISS_EDITING"){!vm.catManage.value.editing}&&
                                    setupPredicate(mark,"CANCEL_DISMISS_DIALOG"){compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()}}
                                mark("CANCEL_STABLE_ENTER")
                                stable(lang,mark={label->mark("CANCEL_"+label)})
                            }catch(t:Throwable){
                                try {
                                    reportSetupLanguageFailure(phase.get(),"NOT_OBSERVED")
                                } finally {
                                    throw t
                                }
                            }
                        }
                        fun renameOffer(row:CategoryPick){
                            tap(action(row,"rename"));waitDialog()
                            val st=vm.catManage.value
                            check(st.editing&&st.editingId==row.id&&st.inputName==row.name&&st.error==null)
                            dialogTitle(localized("重命名分类","Rename category"))
                        }
                        fun childOffer(row:CategoryPick){
                            tap(action(row,"add-child"));waitDialog()
                            val st=vm.catManage.value
                            check(st.editing&&st.editingId==null&&st.parentId==row.id&&
                                st.parentPath==row.pathName&&st.inputName.isEmpty()&&st.error==null)
                            dialogTitle(localized("在「${row.pathName}」下新建","New under ${row.pathName}"))
                        }
                        fun rootOffer(){
                            tap(rootAction());waitDialog()
                            val st=vm.catManage.value
                            check(st.editing&&st.editingId==null&&st.parentId==null&&
                                st.parentPath.isEmpty()&&st.inputName.isEmpty()&&st.error==null)
                            dialogTitle(localized("新建一级分类","New level-1 category"))
                        }
                        fun deleteOffer(row:CategoryPick){
                            tap(action(row,"delete"));waitDialog()
                            check(!vm.catManage.value.editing)
                            dialogTitle(localized("删除「${row.pathName}」？","Delete ${row.pathName}?"))
                            inside(localized("删除","Delete")).assertIsDisplayed().assertHasClickAction()
                            // Never confirm deletion: only prove the exact offer,
                            // then dismiss via the existing Cancel button.
                        }
                        for(lang in listOf(Lang.ZH,Lang.EN)){
                            val prefix=pp+"_"+lang.name
                            setupComplete=true
                            stage(prefix+"_LANGUAGE")
                            val languagePhase=java.util.concurrent.atomic.AtomicReference("LANG_ENTER")
                            val languageOwner=java.util.concurrent.atomic.AtomicReference("NOT_OBSERVED")
                            val languageMark:((String)->Unit)={label:String->languagePhase.set(label)}
                            try {
                                var mountedSize:IntSize?=null
                                languageMark("LANG_RUN_ON_IDLE")
                                compose.runOnIdle{
                                    languageMark("LANG_SET")
                                    I18n.set(lang)
                                }
                                languageMark("LANG_WAIT_IDLE")
                                compose.waitForIdle()
                                languageMark("LANG_ON_ACTIVITY")
                                scenario.onActivity{activity->
                                    // Read-only identity comparison within this
                                    // existing callback. Never keep an Activity
                                    // strongly beyond its original callback.
                                    languageMark("LANG_COMPARE_OWNER")
                                    val reference=mountedOwner
                                    val initial=reference?.get()
                                    languageOwner.set(when{
                                        reference==null->"NOT_OBSERVED"
                                        initial==null->"CLEARED"
                                        initial===activity->"SAME"
                                        else->"DIFFERENT"
                                    })
                                    languageMark("LANG_REQUIRE_OWNER")
                                    check(languageOwner.get()=="SAME")
                                    val bounds=actualActivityProfile(activity,profile){label->languageMark("LANG_"+label)}
                                    mountedSize=mountedViewport(activity,bounds,languageMark)
                                }
                                stable(lang,mark=languageMark)
                                languageMark("LANG_VIEW_SEMANTICS_ROOT")
                                val size=checkNotNull(mountedSize)
                                val root=compose.onRoot().fetchSemanticsNode()
                                val expected=Rect(0f,0f,size.width.toFloat(),size.height.toFloat())
                                check(finite(root.boundsInRoot)&&same(root.boundsInRoot,full(root))&&
                                    same(root.boundsInRoot,expected)&&abs(root.size.width-size.width)<=1&&
                                    abs(root.size.height-size.height)<=1)
                            } catch(t:Throwable){
                                try {
                                    reportSetupLanguageFailure(languagePhase.get(),languageOwner.get())
                                } finally {
                                    // Best effort only: never mask the original test failure.
                                    throw t
                                }
                            }
                            stage(prefix+"_HEADER")
                            val back=node("category-manage.back").assertIsDisplayed().assertIsEnabled().assertHasClickAction()
                            val backNode=back.fetchSemanticsNode()
                            button(backNode,viewport())
                            check(backNode.config[SemanticsProperties.ContentDescription]==listOf(localized("返回","Back")))
                            textLayout(node("category-manage.title",true),localized("分类管理","Category management"),viewport(),profile)
                            stage(prefix+"_ROOT_REACH");rootAction()
                            stage(prefix+"_KEYS")
                            val keyIndex=list().fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
                            val hintIndex=keyIndex("category-manage.hint")
                            val rootIndex=keyIndex("category-manage.root-action")
                            check((hintIndex==0&&rootIndex==-1)||(hintIndex==1&&rootIndex==0))
                            fixture.rows.forEachIndexed{index,row->
                                check(keyIndex("${row.id}_${row.name}")==hintIndex+1+index)
                            }
                            for((rowIndex,row) in fixture.rows.withIndex()){
                                val rp=prefix+"_ROW_"+(rowIndex+1)
                                stage(rp+"_NAME");verifyName(row)
                                stage(rp+"_ACTIONS")
                                val observed=mode(row)
                                stage(rp+"_MODE")
                                if(observed=="INLINE")seenInline=true
                                if(observed=="BELOW_ROW")seenWrapped=true
                                if(profileIndex==0&&row.id==fixture.shortRoot)check(observed=="INLINE")
                                if(profileIndex==4&&row.id==fixture.longRoot)check(observed=="BELOW_ROW")
                            }
                            if(profileIndex in setOf(0,3,4)){
                                val a=fixture.rows.single{it.id==fixture.firstPeer}
                                val b=fixture.rows.single{it.id==fixture.secondPeer}
                                check(a.name==b.name&&a.pathName!=b.pathName&&a.parentId!=b.parentId)
                                stage(prefix+"_RENAME_A_OFFER");renameOffer(a)
                                stage(prefix+"_RENAME_A_CANCEL");cancel(lang)
                                stage(prefix+"_RENAME_B_OFFER");renameOffer(b)
                                stage(prefix+"_RENAME_B_CANCEL");cancel(lang)
                                stage(prefix+"_CHILD_OFFER");childOffer(b)
                                stage(prefix+"_CHILD_CANCEL");cancel(lang)
                                stage(prefix+"_ROOT_OFFER");rootOffer()
                                stage(prefix+"_ROOT_CANCEL");cancel(lang)
                                stage(prefix+"_DELETE_OFFER");deleteOffer(b)
                                stage(prefix+"_DELETE_CANCEL");cancel(lang,deleting=true)
                            }
                            stage(prefix+"_TYPED");stable(lang)
                        }
                        stage(pp+"_BACK")
                        val back=node("category-manage.back").assertIsDisplayed().assertIsEnabled().assertHasClickAction()
                        button(back.fetchSemanticsNode(),viewport());tap(back)
                        compose.runOnIdle{check(closeCount==1)}
                        stable(Lang.EN,1)
                    }
                    } catch(t:Throwable){
                        try {
                            if(!setupComplete){
                                // On a poll timeout this is the last attempted
                                // short-circuit condition; no raw values or error.
                                reportSetupLanguageFailure(setupPhase.get(),"NOT_OBSERVED")
                            }
                        } finally {
                            // Best effort only: even if reporting throws, preserve
                            // the original test failure; no fallback or retry.
                            throw t
                        }
                    }
                }
                stage("MODE_COVERAGE");check(seenInline&&seenWrapped)
            } finally {
                inst.runOnMainSync{I18n.set(Lang.EN)}
                stage("RESTORE_PROFILE");screen(standard)
            }
            stage("FINAL_TYPED")
            check(runBlocking(Dispatchers.IO){snapshot(db)}==before&&prefs.all==baselinePrefs&&
                updatePrefs.all.isEmpty()&&!updateFile.exists())
            stage("DONE")
        } finally { db.close() }
    }
}
