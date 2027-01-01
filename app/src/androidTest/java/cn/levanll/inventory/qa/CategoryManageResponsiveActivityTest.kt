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
    private fun textLayout(n:SemanticsNodeInteraction,expected:String,outer:Rect) {
        val raw=n.assertIsDisplayed().fetchSemanticsNode()
        check(same(raw.boundsInRoot,full(raw))&&fit(raw.boundsInRoot,outer))
        val results=mutableListOf<TextLayoutResult>()
        n.performSemanticsAction(SemanticsActions.GetTextLayoutResult){check(it(results))}
        check(results.size==1)
        val result=results.single()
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

    private fun actualActivityProfile(activity:CategoryManageQaActivity,p:Profile) {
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
                    screen(profile)
                    ActivityScenario.launch(CategoryManageQaActivity::class.java).use{scenario->
                        lateinit var vm:MainViewModel
                        var closeCount=0
                        scenario.onActivity{activity->
                            actualActivityProfile(activity,profile)
                            vm=ViewModelProvider(activity)[MainViewModel::class.java]
                            activity.setContent {
                                InventoryTheme { CategoryManageScreen(vm,onClose={closeCount++}) }
                            }
                        }
                        fun ready() {
                            compose.waitUntil(20000){
                                val inv=vm.inventory.value
                                val st=vm.catManage.value
                                val setting=vm.settings.value
                                st.cats==fixture.rows&&!st.editing&&
                                    inv.ownsVisibleRows&&!inv.loading&&!inv.filterLoadFailed&&
                                    inv.expiredOnLaunch.isEmpty()&&inv.launchExpiryDecision==LaunchExpiryDecision.RESOLVED&&
                                    inv.items.map{it.id}==listOf(fixture.item)&&inv.usedUp.isEmpty()&&
                                    setting.consentLoaded&&!setting.updateChannelAvailable&&!setting.checking
                            }
                            compose.waitForIdle()
                            check(vm.inventory.value.items.single().quantity==3.0)
                        }
                        fun stable(lang:Lang,expectedClose:Int=0){
                            ready()
                            check(compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
                            check(runBlocking(Dispatchers.IO){snapshot(db)}==before&&
                                prefs.all==(baselinePrefs+("lang" to lang.code))&&
                                updatePrefs.all.isEmpty()&&!updateFile.exists()&&ctx.getDatabasePath("inventory.db").exists())
                            compose.runOnIdle{check(closeCount==expectedClose)}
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
                            textLayout(rootText,localized("＋ 一级","+ Level 1"),outer)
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
                            textLayout(label,name,list().fetchSemanticsNode().boundsInRoot)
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
                            check(vm.catManage.value.editing==!deleting)
                            val d=dialog().fetchSemanticsNode()
                            check(compose.onAllNodes(isDialog()).fetchSemanticsNodes().single().id==d.id)
                            val inDialog=hasAnyAncestor(SemanticsMatcher("exact current dialog"){it.id==d.id&&isDialog().matches(it)})
                            val role=SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Button)
                            val buttons=inDialog and role
                            val cancelLabel=localized("取消","Cancel")
                            val confirmLabel=if(deleting)localized("删除","Delete") else localized("保存","Save")
                            val c=compose.onNode(buttons and hasText(cancelLabel)).assertIsDisplayed()
                                .assertIsEnabled().assertHasClickAction()
                            val p=compose.onNode(buttons and hasText(confirmLabel)).assertIsDisplayed()
                                .assertIsEnabled().assertHasClickAction()
                            val cancelId=c.fetchSemanticsNode().id
                            val confirmId=p.fetchSemanticsNode().id
                            val pair=compose.onAllNodes(buttons).fetchSemanticsNodes()
                            check(cancelId!=confirmId&&pair.size==2&&pair.map{it.id}.toSet()==setOf(cancelId,confirmId))
                            val cn=pair.single{it.id==cancelId}
                            val pn=pair.single{it.id==confirmId}
                            check(compose.onAllNodes(isDialog()).fetchSemanticsNodes().single().id==d.id)
                            val dialogBounds=d.boundsInRoot
                            fun exactButton(n:SemanticsNode,label:String):Boolean{
                                return role.matches(n)&&n.config.contains(SemanticsProperties.Text)&&
                                    n.config[SemanticsProperties.Text].map{it.text}==listOf(label)&&
                                    !n.config.contains(SemanticsProperties.Disabled)&&
                                    n.config.contains(SemanticsActions.OnClick)&&
                                    n.config[SemanticsActions.OnClick].action!=null
                            }
                            fun modalBounds(n:SemanticsNode,outer:Rect):Pair<Rect,Rect>{
                                val visual=n.boundsInRoot
                                val touch=n.touchBoundsInRoot
                                check(finite(visual)&&finite(touch)&&same(visual,full(n))&&
                                    fit(visual,outer)&&fit(touch,outer)&&
                                    touch.width>=48f&&touch.height>=48f)
                                return visual to touch
                            }
                            fun safeCenters(cv:Rect,ct:Rect,pt:Rect):Boolean{
                                val x=cv.center.x
                                val y=cv.center.y
                                return (ct.right<=pt.left||pt.right<=ct.left||
                                    ct.bottom<=pt.top||pt.bottom<=ct.top)&&
                                    x>ct.left+1f&&x<ct.right-1f&&y>ct.top+1f&&y<ct.bottom-1f&&
                                    (x<pt.left-1f||x>pt.right+1f||y<pt.top-1f||y>pt.bottom+1f)
                            }
                            check(exactButton(cn,cancelLabel)&&exactButton(pn,confirmLabel))
                            val (cv,ct)=modalBounds(cn,dialogBounds)
                            val (pv,pt)=modalBounds(pn,dialogBounds)
                            check(safeCenters(cv,ct,pt))
                            // performSemanticsAction freshly resolves its selector.
                            // Recheck the exact measured owner and its current two
                            // peers in that final matcher; do not enumerate via
                            // nested Compose queries or invoke the peer's action.
                            val exactCancel=SemanticsMatcher("exact measured current Cancel only"){candidate->
                                if(candidate.id!=cancelId||!exactButton(candidate,cancelLabel))
                                    return@SemanticsMatcher false
                                val ancestors=generateSequence(candidate.parent){it.parent}.take(65).toList()
                                if(ancestors.size>=65)return@SemanticsMatcher false
                                val dialogs=ancestors.filter{isDialog().matches(it)}
                                if(dialogs.size!=1||dialogs.single().id!=d.id)
                                    return@SemanticsMatcher false
                                val currentDialog=dialogs.single()
                                if(currentDialog.boundsInRoot!=dialogBounds)return@SemanticsMatcher false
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
                                if(currentButtons.size!=2||
                                    currentButtons.map{it.id}.toSet()!=setOf(cancelId,confirmId))
                                    return@SemanticsMatcher false
                                val currentCancel=currentButtons.single{it.id==cancelId}
                                val currentPeer=currentButtons.single{it.id==confirmId}
                                if(!exactButton(currentCancel,cancelLabel)||
                                    !exactButton(currentPeer,confirmLabel))
                                    return@SemanticsMatcher false
                                val (ccv,cct)=modalBounds(currentCancel,dialogBounds)
                                val (cpv,cpt)=modalBounds(currentPeer,dialogBounds)
                                val (actualVisual,actualTouch)=modalBounds(candidate,dialogBounds)
                                ccv==cv&&cct==ct&&cpv==pv&&cpt==pt&&
                                    actualVisual==cv&&actualTouch==ct&&safeCenters(ccv,cct,cpt)
                            }
                            compose.onNode(exactCancel).performSemanticsAction(SemanticsActions.OnClick){action->
                                check(action())
                            }
                            compose.waitUntil(10000){!vm.catManage.value.editing&&
                                compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()}
                            stable(lang)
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
                            stage(prefix+"_LANGUAGE")
                            compose.runOnIdle{I18n.set(lang)};compose.waitForIdle()
                            scenario.onActivity{actualActivityProfile(it,profile)}
                            stable(lang)
                            stage(prefix+"_HEADER")
                            val back=node("category-manage.back").assertIsDisplayed().assertIsEnabled().assertHasClickAction()
                            val backNode=back.fetchSemanticsNode()
                            button(backNode,viewport())
                            check(backNode.config[SemanticsProperties.ContentDescription]==listOf(localized("返回","Back")))
                            textLayout(node("category-manage.title",true),localized("分类管理","Category management"),viewport())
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
