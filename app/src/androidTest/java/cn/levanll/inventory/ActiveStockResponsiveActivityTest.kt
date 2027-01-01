package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.data.entity.StockRecordEntity
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.CountDialogState
import cn.levanll.inventory.ui.InventoryScreen
import cn.levanll.inventory.ui.LaunchExpiryDecision
import cn.levanll.inventory.ui.MainViewModel
import cn.levanll.inventory.ui.theme.InventoryTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

/** Actual original debug InventoryScreen and MainViewModel. Fresh owned synthetic emulator only. */
class ActiveStockResponsiveActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private data class Profile(val width: Int, val height: Int, val fonts: Float)
    private val profiles = listOf(Profile(400,800,1f), Profile(320,640,1f),
        Profile(320,640,2f), Profile(240,400,1f), Profile(240,400,2f))
    private data class Row(val id: Long, val name: String, val spec: String, val quantity: String,
        val unitsZh: String, val unitsEn: String, val partial: Boolean, val statuses: Boolean,
        val category: String?, val minusEnabled: Boolean = true)
    private val viewportTag = "qa.active.stock.viewport"
    private fun role(value: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, value)
    private fun fullBounds(node: SemanticsNodeInteraction): Rect {
        val n=node.fetchSemanticsNode()
        return Rect(n.positionInRoot.x,n.positionInRoot.y,n.positionInRoot.x+n.size.width,n.positionInRoot.y+n.size.height)
    }
    private fun fits(a: Rect,b: Rect) =
        a.left>=b.left-1f && a.top>=b.top-1f && a.right<=b.right+1f && a.bottom<=b.bottom+1f
    private fun intersects(a: Rect,b: Rect) =
        a.left < b.right - 1f && b.left < a.right - 1f && a.top < b.bottom - 1f && b.top < a.bottom - 1f
    private fun same(a: Rect,b: Rect) =
        abs(a.left-b.left)<=1f && abs(a.top-b.top)<=1f && abs(a.right-b.right)<=1f && abs(a.bottom-b.bottom)<=1f

    @OptIn(ExperimentalTestApi::class)
    @Test fun activeStockRowsAndScopedOperation() {
        val inst=InstrumentationRegistry.getInstrumentation()
        fun phase(value:String) {
            inst.sendStatus(2,Bundle().apply { putString("qa_active_stock_stage", value) })
        }
        phase("TEST_ENTRY")
        val context=inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator")=="true" &&
            Build.VERSION.SDK_INT==34 && Build.HARDWARE=="ranchu" && Build.MODEL=="sdk_gphone64_x86_64" &&
            Build.FINGERPRINT=="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName=="cn.levanll.inventory" && inst.context.packageName=="cn.levanll.inventory.test" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)!=0 &&
            !context.getDatabasePath("inventory.db").exists())
        phase("DEVICE_ADMITTED")
        val db=AppDatabase.get(context)
        val at=1760000000000L
        val now=System.currentTimeMillis()
        val duplicate="QA same name · 辨别规格 very long product"
        val category="QA root · QA middle · QA leaf"
        val rows=runBlocking(Dispatchers.IO) {
            db.withTransaction {
                val r=db.categoryDao().insert(CategoryEntity(name="QA root",createdAt=at))
                val m=db.categoryDao().insert(CategoryEntity(name="QA middle",parentId=r,depth=2,createdAt=at))
                val l=db.categoryDao().insert(CategoryEntity(name="QA leaf",parentId=m,depth=3,createdAt=at))
                fun entity(name:String,spec:String,amount:Double,unit:String,cat:Long?=null,status:Boolean=false)=
                    ItemEntity(name=name,spec=spec,unit=unit,quantity=amount,categoryId=cat,
                        lowThreshold=if(status) 2.0 else 0.0,
                        expiryEnabled=status,productionDate=if(status) now else null,
                        shelfLifeDays=if(status) 2 else null,createdAt=at,updatedAt=at)
                suspend fun add(e:ItemEntity):Long {
                    val id=db.itemDao().insert(e)
                    db.recordDao().insert(StockRecordEntity(itemId=id,type=RecType.IN,delta=e.quantity,
                        beforeQty=0.0,afterQty=e.quantity,reason="MANUAL",createdAt=at))
                    return id
                }
                val short=add(entity("QA A","S",3.0,"件"))
                val part=add(entity(duplicate,"规格 A · small package",0.5,"件",l,true))
                val large=add(entity(duplicate,"规格 B · very large package",123456.75,"克",l))
                repeat(12){i->add(entity("QA scroll filler %02d".format(i),"",3.0,"件",l))}
                // Keep every earlier fixture ID and quantity. An ordinary 0.5 件
                // remainder is not eligible for a step-1 removal; a 0.5 克
                // remainder is eligible under the existing step-10 contract.
                val gramRemainder=add(entity("QA gram remainder","QA step-10 remainder",0.5,"克",l))
                listOf(Row(short,"QA A","S","3","件","pcs",false,false,null),
                    Row(part,duplicate,"规格 A · small package","0.5","件","pcs",false,true,category,minusEnabled=false),
                    Row(large,duplicate,"规格 B · very large package","123456.75","克","g",false,false,category),
                    Row(gramRemainder,"QA gram remainder","QA step-10 remainder","0.5","克","g",true,false,category))
            }
        }
        phase("FIXTURE_COMMITTED")
        fun snapshot()=runBlocking(Dispatchers.IO){
            RecoverySnapshotDecoderV1.decode(RecoveryCapture(db).capture("qa-active-stock",at))
        }
        fun structure()=runBlocking(Dispatchers.IO){db.withTransaction {
            val sql=db.openHelper.readableDatabase
            val out=ArrayList<String?>()
            for(q in listOf("PRAGMA user_version","SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY type,name")){
                sql.query(q).use{c->while(c.moveToNext())for(i in 0 until c.columnCount)out.add(if(c.isNull(i))null else c.getString(i))}
            }
            out
        }}
        val prefs=context.getSharedPreferences("i18n",android.content.Context.MODE_PRIVATE)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm:MainViewModel
            val profile=mutableStateOf(profiles.first())
            val focusProbe=mutableStateOf(false)
            var focusProbeOwner:Any?=null
            var openInbound=0
            var profileDensity:Density?=null
            var measure: ((String,Int,FontWeight?,Int)->TextLayoutResult)?=null
            scenario.onActivity { activity ->
                vm=ViewModelProvider(activity)[MainViewModel::class.java]
                I18n.set(Lang.ZH)
                activity.setContent {
                    InventoryTheme {
                        val p=profile.value
                        // Android Density(Context) uses platform-configured font conversion;
                        // synthetic bounded viewport, not a system settings mutation.
                        val d=remember(p){Density(activity.createConfigurationContext(
                            Configuration(activity.resources.configuration).apply{fontScale=p.fonts}))}
                        CompositionLocalProvider(LocalDensity provides d) {
                            val measurer=rememberTextMeasurer()
                            val style=LocalTextStyle.current
                            profileDensity=d
                            measure={txt,sp,weight,maxWidth -> measurer.measure(AnnotatedString(txt),
                                style=style.copy(fontSize=sp.sp,fontWeight=weight?:style.fontWeight),
                                constraints=Constraints(maxWidth=maxWidth))}
                            Box(Modifier.fillMaxSize()){
                                Box(Modifier.size(p.width.dp,p.height.dp).testTag(viewportTag)){
                                    key(if(focusProbe.value) "stable-focus-probe" else p){
                                        val owner=remember{Any()}
                                        if(focusProbe.value)focusProbeOwner=owner
                                        InventoryScreen(vm,onOpenInbound={openInbound++})
                                    }
                                }
                            }
                        }
                    }
                }
            }
            phase("ACTIVITY_ATTACHED")
            fun ready()=compose.waitUntil(20000){
                val inv=vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && !inv.filterLoadFailed &&
                    inv.expiredOnLaunch.isEmpty() && inv.launchExpiryDecision==LaunchExpiryDecision.RESOLVED && rows.all{r->inv.items.any{it.id==r.id}} &&
                    vm.settings.value.consentLoaded
            }
            ready();compose.waitForIdle()
            phase("INITIAL_READY")
            val baseline=snapshot();val schema=structure();val baselinePrefs=prefs.all.toMap()
            check(baseline.items.size>=16 && baseline.records.size>=16)
            phase("FIXTURE_MINUS_CONTRACT")
            val ordinary=baseline.items.single{it.id==rows[1].id}
            val gram=baseline.items.single{it.id==rows[3].id}
            check(ordinary.quantity==0.5 && ordinary.unit=="件" && !rows[1].partial && !rows[1].minusEnabled)
            check(gram.name=="QA gram remainder" && gram.spec=="QA step-10 remainder" &&
                gram.quantity==0.5 && gram.unit=="克" && gram.categoryId==ordinary.categoryId &&
                !gram.expiryEnabled && gram.lowThreshold==0.0 && rows[3].partial && rows[3].minusEnabled)
            val gramRecord=baseline.records.single{it.itemId==gram.id}
            check(gramRecord.type==RecType.IN && gramRecord.delta==0.5 &&
                gramRecord.beforeQty==0.0 && gramRecord.afterQty==0.5 && gramRecord.reason=="MANUAL")
            val list=compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and
                hasTestTag("inventory.stock.list") and hasAnyAncestor(hasTestTag(viewportTag)))
            fun tag(s:String,unmerged:Boolean=false)=compose.onNodeWithTag(s,useUnmergedTree=unmerged)
            fun detail(prefix:String?,condition:String) {
                if(prefix!=null) phase("D_${prefix}_$condition")
            }
            fun reveal(s:String,unmerged:Boolean=false,diagnostic:String?=null):SemanticsNodeInteraction {
                val anchor=if(unmerged) {
                    val id=s.substringAfterLast(".")
                    if(s.startsWith("active-stock.amount.") || s.startsWith("active-stock.count-label.")) "physical-count.entry.$id"
                    else "active-stock.identity.$id"
                } else s
                // Preserve the first short-row witness's original extra lookups.
                // LongA and P4 short-row diagnostics only mark existing calls.
                if(diagnostic?.startsWith("LONGA_")!=true && diagnostic?.startsWith("P4_SHORT_")!=true) {
                    detail(diagnostic,"LIST_LOOKUP")
                    if(diagnostic!=null) list.fetchSemanticsNode()
                }
                detail(diagnostic,"LIST_ANCHOR_SCROLL")
                list.performScrollToNode(hasTestTag(anchor))
                detail(diagnostic,"TARGET_LOOKUP")
                val target=tag(s,unmerged)
                if(diagnostic!=null && !diagnostic.startsWith("LONGA_") &&
                    !diagnostic.startsWith("P4_SHORT_")) target.fetchSemanticsNode()
                detail(diagnostic,"TARGET_SCROLL")
                target.performScrollTo()
                detail(diagnostic,"TARGET_DISPLAY")
                return target.assertIsDisplayed()
            }
            // Identity text remains directly measurable through its actual text
            // semantics. Decorative counter text is intentionally semantics-cleared;
            // keep that accessibility behavior, inspect tagged real visual layout
            // size and independently measure the exact text with actual current style.
            fun directText(t:String,expected:String?=null,diagnostic:String?=null) {
                val node=reveal(t,true,diagnostic)
                detail(diagnostic,"VISUAL_BOUNDS")
                val b=node.fetchSemanticsNode()
                check(same(b.boundsInRoot,fullBounds(node)))
                detail(diagnostic,"TEXT_LAYOUT_ACTION")
                val results=mutableListOf<TextLayoutResult>()
                node.performSemanticsAction(SemanticsActions.GetTextLayoutResult){it(results)}
                detail(diagnostic,"TEXT_LAYOUT_SINGLE")
                val result=results.single()
                detail(diagnostic,"TEXT_EXACT")
                if(expected!=null)check(result.layoutInput.text.text==expected)
                else check(result.layoutInput.text.text.isNotBlank())
                detail(diagnostic,"TEXT_OVERFLOW")
                // Compose 1.6.8's plain String Text semantics reconstructs
                // MultiParagraph at the parent's old max width, while keeping
                // the real intrinsic Paragraph layoutSize. A width-only
                // mismatch is NOT sufficient evidence of clipped glyphs.
                // The hosted gate independently proves exact 1.6.8 resolution.
                detail(diagnostic,"TEXT_HEIGHT")
                check(!result.didOverflowHeight && !result.multiParagraph.didExceedMaxLines)
                val widthOnly=result.didOverflowWidth
                detail(diagnostic,if(widthOnly)"TEXT_WIDTH_RECONSTRUCTED" else "TEXT_WIDTH_DIRECT")
                var witness:TextLayoutResult?=null
                detail(diagnostic,"TEXT_WIDTH_SOURCE")
                if(widthOnly) {
                    val input=result.layoutInput
                    check(result.hasVisualOverflow && input.constraints.hasBoundedWidth &&
                        input.constraints.minWidth==0 && input.constraints.minHeight==0 &&
                        input.constraints.maxWidth>result.size.width &&
                        result.multiParagraph.width==input.constraints.maxWidth.toFloat() &&
                        input.placeholders.isEmpty() && input.text.spanStyles.isEmpty() &&
                        input.text.paragraphStyles.isEmpty() && input.softWrap &&
                        input.maxLines==Int.MAX_VALUE && input.overflow==TextOverflow.Clip)
                } else check(!result.hasVisualOverflow && !result.didOverflowWidth && !result.didOverflowHeight)
                detail(diagnostic,"TEXT_NATIVE_SIZE")
                if(widthOnly) {
                    check(result.size.width>0 && result.size.height>0)
                    if(t.startsWith("active-stock.expiry.")) {
                        // ExpiryBadge's only known explicit content inset.
                        val d=checkNotNull(profileDensity)
                        val px=with(d){5.dp.roundToPx()}
                        val py=with(d){2.dp.roundToPx()}
                        check(b.size==result.size ||
                            (b.size.width==result.size.width+2*px && b.size.height==result.size.height+2*py))
                    } else check(b.size==result.size)
                }
                detail(diagnostic,"TEXT_REMEASURE")
                if(widthOnly) {
                    val input=result.layoutInput
                    compose.runOnIdle {
                        witness=TextMeasurer(input.fontFamilyResolver,input.density,input.layoutDirection,cacheSize=0)
                            .measure(input.text,style=input.style,overflow=input.overflow,softWrap=input.softWrap,
                                maxLines=input.maxLines,placeholders=input.placeholders,
                                constraints=Constraints(maxWidth=result.size.width,maxHeight=result.size.height),
                                layoutDirection=input.layoutDirection,density=input.density,
                                fontFamilyResolver=input.fontFamilyResolver,skipCache=true)
                    }
                }
                detail(diagnostic,"TEXT_REMEASURE_OVERFLOW")
                if(widthOnly) {
                    val measured=checkNotNull(witness)
                    check(!measured.hasVisualOverflow && !measured.didOverflowWidth && !measured.didOverflowHeight &&
                        !measured.multiParagraph.didExceedMaxLines && measured.size==result.size)
                    check(measured.layoutInput.text==result.layoutInput.text &&
                        measured.layoutInput.style==result.layoutInput.style &&
                        measured.layoutInput.density==result.layoutInput.density &&
                        measured.layoutInput.fontFamilyResolver===result.layoutInput.fontFamilyResolver &&
                        measured.layoutInput.layoutDirection==result.layoutInput.layoutDirection)
                }
                detail(diagnostic,"TEXT_LINE_RANGES")
                if(widthOnly) {
                    val measured=checkNotNull(witness)
                    check(result.lineCount>0 && measured.lineCount==result.lineCount &&
                        result.getLineEnd(result.lineCount-1)==result.layoutInput.text.length &&
                        measured.getLineEnd(measured.lineCount-1)==result.layoutInput.text.length)
                    for(line in 0 until result.lineCount) {
                        check(!result.isLineEllipsized(line) && !measured.isLineEllipsized(line) &&
                            result.getLineStart(line)==measured.getLineStart(line) &&
                            result.getLineEnd(line)==measured.getLineEnd(line) &&
                            result.getLineEnd(line,visibleEnd=true)==measured.getLineEnd(line,visibleEnd=true))
                    }
                }
                detail(diagnostic,"TEXT_LINE_BOUNDS")
                if(widthOnly) {
                    val measured=checkNotNull(witness)
                    val box=Rect(0f,0f,result.size.width.toFloat(),result.size.height.toFloat())
                    fun finite(r:Rect)=listOf(r.left,r.top,r.right,r.bottom).all{it.isFinite()} &&
                        r.width>=0f && r.height>=0f
                    fun lineBox(r:TextLayoutResult,line:Int)=Rect(r.getLineLeft(line),r.getLineTop(line),
                        r.getLineRight(line),r.getLineBottom(line))
                    for(line in 0 until result.lineCount) {
                        val a=lineBox(result,line);val c=lineBox(measured,line)
                        check(finite(a) && finite(c) && fits(a,box) && fits(c,box) && same(a,c))
                    }
                }
                detail(diagnostic,"TEXT_GLYPH_BOUNDS")
                if(widthOnly) {
                    val measured=checkNotNull(witness)
                    val box=Rect(0f,0f,result.size.width.toFloat(),result.size.height.toFloat())
                    fun finite(r:Rect)=listOf(r.left,r.top,r.right,r.bottom).all{it.isFinite()} &&
                        r.width>=0f && r.height>=0f
                    for(offset in result.layoutInput.text.indices) {
                        val a=result.getBoundingBox(offset);val c=measured.getBoundingBox(offset)
                        check(finite(a) && finite(c) && fits(a,box) && fits(c,box) && same(a,c))
                    }
                }
                detail(diagnostic,"TEXT_SIZE")
                check(result.size.width<=b.size.width && result.size.height<=b.size.height)
            }
            fun measureFits(txt:String,size:Int,weight:FontWeight?,w:Int,h:Int) {
                check(w>0 && h>0)
                lateinit var layout:TextLayoutResult
                compose.runOnIdle { layout=checkNotNull(measure)(txt,size,weight,w) }
                check(!layout.hasVisualOverflow && layout.size.width<=w && layout.size.height<=h)
            }
            fun decorative(t:String,txt:String,size:Int,weight:FontWeight?=null,diagnostic:String?=null) {
                val n=reveal(t,true,diagnostic)
                detail(diagnostic,"VISUAL_BOUNDS")
                val b=n.fetchSemanticsNode()
                check(same(b.boundsInRoot,fullBounds(n)))
                detail(diagnostic,"TEXT_MEASURE")
                measureFits(txt,size,weight,b.size.width,b.size.height)
            }
            fun viewport():Rect=tag(viewportTag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            fun verifyCompactChrome(prefix:String) {
                fun chromePhase(name:String)=phase(prefix+"_COMPACT_CHROME_"+name)
                chromePhase("REGIONS")
                val header=tag("inventory.header.scroll").assertIsDisplayed()
                val h=header.fetchSemanticsNode().boundsInRoot
                val stock=list.fetchSemanticsNode().boundsInRoot
                val density=checkNotNull(profileDensity).density
                check(h.height>=48f*density && stock.height>=48f*density &&
                    fits(h,viewport()) && fits(stock,viewport()) && !intersects(h,stock))
                fun headerControl(target:String, minimum:Boolean=false) {
                    if(prefix=="P5_ZH" && target=="inventory.header.search") {
                        // Same reads/actions and short-circuit predicate order;
                        // finite receipt only for the exact failed search witness.
                        chromePhase("SEARCH_LOOKUP")
                        val n=tag(target)
                        chromePhase("SEARCH_SCROLL")
                        n.performScrollTo()
                        chromePhase("SEARCH_DISPLAY")
                        n.assertIsDisplayed()
                        chromePhase("SEARCH_VISUAL")
                        val visual=n.fetchSemanticsNode().boundsInRoot
                        chromePhase("SEARCH_UNCLIPPED")
                        val full=fullBounds(n)
                        // Categorize existing rectangle witnesses only; no raw
                        // coordinates, extra UI reads, or change to the checks.
                        val valid=listOf(visual,full,h).all { r ->
                            listOf(r.left,r.top,r.right,r.bottom).all{it.isFinite()} &&
                                r.width>=0f && r.height>=0f
                        }
                        val xMismatch=abs(visual.left-full.left)>1f || abs(visual.right-full.right)>1f
                        val yMismatch=abs(visual.top-full.top)>1f || abs(visual.bottom-full.bottom)>1f
                        chromePhase("SEARCH_AXIS_"+when {
                            !valid -> "INVALID"
                            xMismatch && yMismatch -> "BOTH"
                            xMismatch -> "X"
                            yMismatch -> "Y"
                            else -> "NONE"
                        })
                        // A dimension greater than the header plus two pixels
                        // cannot fit even with one pixel tolerance on each edge.
                        val widthShort=full.width>h.width+2f
                        val heightShort=full.height>h.height+2f
                        chromePhase("SEARCH_CAP_"+when {
                            !valid -> "INVALID"
                            widthShort && heightShort -> "BOTH_SHORT"
                            widthShort -> "WIDTH_SHORT"
                            heightShort -> "HEIGHT_SHORT"
                            else -> "NOT_PROVEN_SHORT"
                        })
                        check(same(visual,full))
                        chromePhase("SEARCH_HEADER_FIT")
                        check(fits(visual,h))
                        if(minimum){
                            chromePhase("SEARCH_MIN_WIDTH")
                            check(visual.width+1f>=48f*density)
                            chromePhase("SEARCH_MIN_HEIGHT")
                            check(visual.height+1f>=48f*density)
                        }
                    } else {
                        val n=tag(target).performScrollTo().assertIsDisplayed()
                        val visual=n.fetchSemanticsNode().boundsInRoot
                        check(same(visual,fullBounds(n)) && fits(visual,h))
                        if(minimum)check(visual.width+1f>=48f*density && visual.height+1f>=48f*density)
                    }
                }
                chromePhase("LANGUAGE")
                headerControl("inventory.header.language")
                chromePhase("SEARCH")
                headerControl("inventory.header.search",true)
                chromePhase("PICKER")
                headerControl("hierarchy-picker.open",true)
                chromePhase("HINT")
                headerControl("inventory.header.hint.dismiss")
                chromePhase("RECENT_REGION")
                headerControl("inventory.header.recent")
                chromePhase("RECENT_IDS")
                val recent=vm.inventory.value.recent.map { it.id }
                check(recent.size==3 && recent.distinct().size==3)
                recent.forEachIndexed { i,id ->
                    chromePhase("RECENT_${i+1}")
                    headerControl("inventory.header.recent.$id")
                }
                for((t,label) in listOf("restock.open" to "RESTOCK","expiry.review.open" to "EXPIRY","inventory.footer.add" to "ADD")){
                    chromePhase(label)
                    val n=tag(t).assertIsDisplayed()
                    val visual=n.fetchSemanticsNode().boundsInRoot
                    check(same(visual,fullBounds(n)) && fits(visual,viewport()) &&
                        !intersects(visual,stock) && visual.width+1f>=48f*density &&
                        visual.height+1f>=48f*density)
                }
            }
            fun controls(row:Row,lang:Lang,diagnostic:Boolean=false,longDiagnostic:Boolean=false,
                narrowDiagnostic:Boolean=false) {
                fun label(value:String)=if(narrowDiagnostic)"P4_SHORT_$value"
                    else if(longDiagnostic)"LONGA_$value" else if(diagnostic)value else null
                fun mark(value:String)=detail(label("CONTROLS"),value)
                val i=row.id
                val minus="active-stock.minus.$i";val count="physical-count.entry.$i";val plus="active-stock.plus.$i"
                val unit=if(lang==Lang.ZH)row.unitsZh else row.unitsEn
                val subject=if(lang==Lang.ZH) "${row.name}（${row.spec}）" else "${row.name} (${row.spec})"
                val minusText=if(row.partial) "−0.5" else "−"
                val minusDesc=if(lang==Lang.ZH)(if(row.partial) "出库 0.5 $unit" else "减少库存")+"：$subject"
                    else (if(row.partial) "Remove 0.5 $unit" else "Remove stock")+": $subject"
                val countDesc=if(lang==Lang.ZH) "实盘盘点：$subject，账面数量 ${row.quantity} $unit"
                    else "Count physical stock: $subject, recorded ${row.quantity} $unit"
                val plusDesc=if(lang==Lang.ZH)"增加库存：$subject" else "Add stock: $subject"
                val tags=listOf(minus,count,plus)
                val labels=listOf(minusDesc,countDesc,plusDesc)
                reveal(minus,diagnostic=label("MINUS_ANCHOR"))
                // Read same-layout un-clipped rectangles before each individual
                // scroll, then prove each actual touch rect equals its visual rect.
                mark("PEER_BOUNDS")
                val full=tags.map { fullBounds(tag(it)) }
                mark("PEER_NONOVERLAP")
                for(a in full.indices)for(b in a+1 until full.size)check(!intersects(full[a],full[b]))
                mark("DENSITY")
                val density=checkNotNull(profileDensity).density
                tags.forEachIndexed { k,t->
                    val d=label(listOf("MINUS","COUNT","PLUS")[k])
                    val n=reveal(t,diagnostic=d)
                    val enabled=k!=0 || row.minusEnabled
                    detail(d,if(enabled)"ENABLED" else "DISABLED")
                    if(enabled)n.assertIsEnabled() else n.assertIsNotEnabled()
                    // Compose marks disabled separately from OnClick metadata.
                    // Keep the semantic assertion and never invoke a disabled target.
                    detail(d,"CLICK_ACTION")
                    n.assertHasClickAction()
                    detail(d,"BUTTON_ROLE")
                    n.assert(role(Role.Button))
                    detail(d,"EXACT_DESCRIPTION")
                    n.assertContentDescriptionEquals(labels[k])
                    detail(d,"VISUAL_WITNESSES")
                    val node=n.fetchSemanticsNode()
                    val visual=node.boundsInRoot;val touch=node.touchBoundsInRoot
                    val outer=list.fetchSemanticsNode().boundsInRoot
                    detail(d,"VISUAL_FIT")
                    if(d=="P4_SHORT_MINUS") {
                        // Same short-circuit predicates, same existing geometry reads.
                        detail(d,"VISUAL_UNCLIPPED")
                        check(same(visual,fullBounds(n)))
                        detail(d,"VISUAL_LIST_FIT")
                        check(fits(visual,outer))
                        detail(d,"VISUAL_VIEWPORT_FIT")
                        check(fits(visual,viewport()))
                    } else check(same(visual,fullBounds(n)) && fits(visual,outer) && fits(visual,viewport()))
                    detail(d,"MINIMUM_48DP")
                    check(visual.width>=48f*density-1f && visual.height>=48f*density-1f)
                    detail(d,"TOUCH_FIT")
                    check(same(visual,touch) && fits(touch,outer) && fits(touch,viewport()))
                    if(k!=1){
                        detail(d,"LABEL_MEASURE")
                        val padX=(8*density).toInt();val padY=(4*density).toInt()
                        measureFits(if(k==0)minusText else "＋",if(k==0&&row.partial)12 else 19,null,
                            node.size.width-padX,node.size.height-padY)
                    }
                }
                decorative("active-stock.amount.$i","${row.quantity} $unit",17,FontWeight.Medium,label("AMOUNT"))
                decorative("active-stock.count-label.$i",if(lang==Lang.ZH)"盘点" else "Count",11,diagnostic=label("COUNT_LABEL"))
                reveal("active-stock.identity.$i",diagnostic=label("IDENTITY"))
                mark("IDENTITY_PEER_BOUNDS")
                val identity=fullBounds(tag("active-stock.identity.$i"))
                val after=tags.map { fullBounds(tag(it)) }
                mark("IDENTITY_NONOVERLAP")
                check(after.none{intersects(identity,it)})
                if(profile.value.width==400 && profile.value.fonts==1f && row.id==rows.first().id){
                    mark("NORMAL_IDENTITY_LEFT")
                    check(identity.right<=after.first().left+1f)
                    mark("NORMAL_CONTROL_ORDER")
                    check(after[0].right<=after[1].left+1f && after[1].right<=after[2].left+1f)
                }
                if(profile.value.width==240 && profile.value.fonts==2f && row.statuses)
                    check(identity.bottom<=after.minOf{it.top}+1f)
            }
            fun verifyRow(row:Row,lang:Lang,diagnostic:Boolean=false,longDiagnostic:Boolean=false,
                narrowDiagnostic:Boolean=false) {
                fun label(value:String)=if(narrowDiagnostic)"P4_SHORT_$value"
                    else if(longDiagnostic)"LONGA_$value" else if(diagnostic)value else null
                fun longLabel(value:String)=if(longDiagnostic)"LONGA_$value" else null
                val i=row.id
                directText("active-stock.name.$i",row.name,label("NAME"))
                directText("active-stock.spec.$i",row.spec,label("SPEC"))
                row.category?.let{directText("active-stock.category.$i",it,longLabel("CATEGORY"))}
                if(row.statuses){
                    directText("active-stock.expiry.$i",diagnostic=longLabel("EXPIRY"))
                    directText("active-stock.low.$i",if(lang==Lang.ZH)"偏低" else "Low",longLabel("LOW"))
                }
                controls(row,lang,diagnostic,longDiagnostic,narrowDiagnostic)
            }
            profiles.forEachIndexed { ix,p->
                compose.runOnIdle { profile.value=p }
                compose.waitForIdle();ready()
                for(lang in listOf(Lang.ZH,Lang.EN)){
                    compose.runOnIdle { I18n.set(lang) }
                    compose.waitForIdle()
                    val prefix="P${ix+1}_${lang.name}"
                    phase(prefix+"_VIEWPORT")
                    val d=checkNotNull(profileDensity)
                    val v=viewport()
                    check(abs(v.width-p.width*d.density)<=1f && abs(v.height-p.height*d.density)<=1f)
                    check(d.fontScale==p.fonts && I18n.lang==lang)
                    if(p.fonts==2f)with(d){check(30.sp.toPx()/10.sp.toPx()<2.99f)}
                    if(ix>=3){phase(prefix+"_COMPACT_CHROME");verifyCompactChrome(prefix)}
                    phase(prefix+"_ROW_SHORT");verifyRow(rows[0],lang,diagnostic=ix==0 && lang==Lang.ZH,
                        narrowDiagnostic=ix==3 && lang==Lang.ZH)
                    phase(prefix+"_ROW_LONGA");verifyRow(rows[1],lang,longDiagnostic=ix==0 && lang==Lang.ZH)
                    phase(prefix+"_ROW_LONGB");verifyRow(rows[2],lang)
                    phase(prefix+"_ROW_PARTIAL");verifyRow(rows[3],lang)
                    phase(prefix+"_DONE")
                }
            }
            phase("FOCUS_PROBE_ENTER")
            compose.runOnIdle{I18n.set(Lang.ZH);profile.value=profiles.first();focusProbe.value=true}
            compose.waitForIdle();ready()
            val owner=compose.runOnIdle{checkNotNull(focusProbeOwner)}
            var activityOwner:MainActivity?=null
            scenario.onActivity { activityOwner=it }
            check(activityOwner!=null)
            fun sameFocusProbe(p:Profile) {
                compose.runOnIdle{check(focusProbeOwner===owner)}
                scenario.onActivity { check(it===activityOwner) }
                val d=checkNotNull(profileDensity)
                val v=viewport()
                check(abs(v.width-p.width*d.density)<=1f &&
                    abs(v.height-p.height*d.density)<=1f && d.fontScale==p.fonts)
            }
            val search=tag("inventory.header.search")
            fun assertQueryFocus() {
                search.assertIsFocused().assert(SemanticsMatcher.expectValue(
                    SemanticsProperties.EditableText,AnnotatedString("QA A")))
            }
            fun exactCursor() {
                val inv=vm.inventory.value
                check(inv.keyword=="QA A" && inv.ownsVisibleRows && !inv.loading &&
                    !inv.filterLoadFailed && inv.items.map{it.id}==listOf(rows.first().id))
                assertQueryFocus()
                search.assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange,TextRange(2)))
            }
            phase("FOCUS_PROBE_ORDINARY")
            sameFocusProbe(profiles.first())
            tag("inventory.header.scroll").assertDoesNotExist()
            phase("FOCUS_PROBE_CLICK")
            search.assertIsDisplayed().performClick().assertIsFocused()
            phase("FOCUS_PROBE_FILTER")
            search.performTextReplacement("QA A")
            compose.waitUntil(15000){
                val inv=vm.inventory.value
                inv.keyword=="QA A" && inv.ownsVisibleRows && !inv.loading &&
                    !inv.filterLoadFailed && inv.items.map{it.id}==listOf(rows.first().id)
            }
            compose.waitForIdle();assertQueryFocus()
            phase("FOCUS_PROBE_SELECTION")
            search.performTextInputSelection(TextRange(2))
            exactCursor()
            phase("FOCUS_PROBE_COMPACT")
            compose.runOnIdle{profile.value=profiles[3]}
            compose.waitForIdle();sameFocusProbe(profiles[3]);exactCursor()
            val header=tag("inventory.header.scroll").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val searchVisual=search.fetchSemanticsNode().boundsInRoot
            val d=checkNotNull(profileDensity).density
            check(same(searchVisual,fullBounds(search)) && fits(searchVisual,header) &&
                searchVisual.width+1f>=48f*d && searchVisual.height+1f>=48f*d)
            phase("FOCUS_PROBE_RETURN")
            compose.runOnIdle{profile.value=profiles.first()}
            compose.waitForIdle();sameFocusProbe(profiles.first());exactCursor()
            tag("inventory.header.scroll").assertDoesNotExist()
            phase("FOCUS_PROBE_CLEAR")
            search.performTextReplacement("")
            compose.waitUntil(15000){vm.inventory.value.keyword.isEmpty()}
            ready();compose.waitForIdle()
            search.assertIsFocused().assert(SemanticsMatcher.expectValue(
                SemanticsProperties.EditableText,AnnotatedString("")))
            val cleared=vm.inventory.value
            check(cleared.keyword.isEmpty() && cleared.ownsVisibleRows && !cleared.loading &&
                !cleared.filterLoadFailed && cleared.items.size==baseline.items.size &&
                cleared.items.map{it.id}.toSet()==baseline.items.map{it.id}.toSet())
            phase("FOCUS_PROBE_EXIT")
            compose.runOnIdle{focusProbe.value=false}
            compose.waitForIdle();ready()
            check(snapshot()==baseline && structure()==schema && prefs.all.toMap()==baselinePrefs && openInbound==0)
            phase("PRESERVATION")
            val target=rows.first()
            val start=System.currentTimeMillis()
            phase("ACTION_PLUS")
            reveal("active-stock.plus.${target.id}").performClick()
            compose.waitUntil(15000){vm.inventory.value.ownsVisibleRows && !vm.inventory.value.loading &&
                vm.inventory.value.items.any{it.id==target.id && it.quantity==4.0}}
            val after=snapshot()
            val changed=after.items.single{it.id==target.id}
            val original=baseline.items.single{it.id==target.id}
            check(changed.updatedAt in start..System.currentTimeMillis())
            check(changed==original.copy(quantity=4.0,updatedAt=changed.updatedAt))
            val record=after.records.single{r->baseline.records.none{it.id==r.id}}
            check(record.id==baseline.sequences.stockRecord+1 && record.itemId==target.id &&
                record.type==RecType.IN && record.delta==1.0 && record.beforeQty==3.0 && record.afterQty==4.0 &&
                record.reason=="MANUAL" && record.batchId==null && record.note=="Quick add" && record.revertedBy==null &&
                record.createdAt in start..System.currentTimeMillis())
            check(after==baseline.copy(items=baseline.items.map{if(it.id==target.id)changed else it},
                records=baseline.records+record,
                sequences=baseline.sequences.copy(stockRecord=record.id)))
            check(structure()==schema && prefs.all.toMap()==baselinePrefs && openInbound==0)
            phase("ACTION_DELTA")
            phase("COUNT_PREVIEW")
            reveal("physical-count.entry.${target.id}").performClick()
            compose.waitUntil(15000){vm.physicalCountDialog.value is CountDialogState.Ready}
            tag("physical-count.recorded").performScrollTo().assertIsDisplayed().assertTextEquals("账面数量：4 件")
            tag("physical-count.input").performScrollTo().performTextReplacement("5")
            tag("physical-count.confirm").assertIsEnabled()
            phase("COUNT_CANCEL")
            tag("physical-count.close").performClick()
            compose.waitUntil(15000){vm.physicalCountDialog.value==CountDialogState.Closed}
            check(snapshot()==after && structure()==schema && prefs.all.toMap()==baselinePrefs && openInbound==0)
            phase("FINAL_TYPED")
        }
        phase("TEST_COMPLETE")
    }
}
