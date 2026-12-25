package cn.levanll.inventory

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.os.Build
import android.util.Log
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.db.SeedData
import cn.levanll.inventory.domain.InboundInput
import cn.levanll.inventory.domain.InventoryService
import cn.levanll.inventory.domain.RecType
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.startOfDay
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.CountDialogState
import cn.levanll.inventory.ui.LaunchExpiryDecision
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil

/** Actual private debug app. Seeds only before the invariant baseline. */
@OptIn(ExperimentalTestApi::class)
class ActiveStockResponsiveActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    private enum class Profile(val width: Int, val font: Float, val branch: String) {
        WIDE(480, 1f, "normal"), REGULAR(400, 1f, "compact"),
        LARGE_TEXT(320, 2f, "stacked"), NARROW(240, 1f, "stacked")
    }
    private enum class Phase {
        ADMISSION, PROFILE_ACTIVITY_REAL, SYNTHETIC_BASELINE_READY, MEASURED_ACTIVE_BRANCH,
        ALL_NINE_ACTIVE_TARGETS_DISJOINT, ALL_NINE_CANONICAL_UNIT_SEMANTICS,
        TWIN_SCOPE_LOW_EXPIRY_PARTIAL, INBOUND_IDENTITY_CANCEL_UNCHANGED,
        COUNT_PREVIEW_CANCEL_UNCHANGED, JOURNAL_SCOPE_CLOSE_UNCHANGED,
        EXACT_HIERARCHY_READ_ONLY, USED_UP_ACCESS_UNCHANGED,
        DATABASE_SIX_SEQUENCE_UNCHANGED, UI_FINISHED_NO_STOCK_DML
    }
    private enum class Locator {
        GUARD, PREFERENCES, SEED, BASELINE, ACTIVITY, PROFILE, READY, ROOT, LIST, SCROLL,
        CARD, ANCESTOR, IDENTITY, MINUS, COUNT, PLUS, JOURNAL, UNIT, NAME, SPEC,
        GEOMETRY, TEXT_COHERENCE, CATEGORY, LOW, EXPIRY, INBOUND, BACK,
        COUNT_DIALOG, JOURNAL_DIALOG, HIERARCHY, USED_UP, FOOTER, SNAPSHOT
    }
    private var phase = Phase.ADMISSION
    private var locator = Locator.GUARD
    private var english = false
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var vm: MainViewModel
    private lateinit var automation: UiAutomation
    private lateinit var activityIdentity: MainActivity
    private var appWindow = -1
    private val targetPackage = "cn.levanll.inventory.next"
    private enum class Modal(val scopeTag: String) {
        COUNT("physical-count.dialog"), JOURNAL("item-journal.dialog"), HIERARCHY("hierarchy-picker.dialog")
    }
    private fun label(zh: String, en: String) = if (english) en else zh
    private fun requireAt(where: Locator, ok: Boolean) {
        locator = where
        if (!ok) throw AssertionError("PHASE_${phase.name}_LOCATOR_${locator.name}")
    }
    private fun mark(next: Phase) {
        phase = next
        Log.i("NEXT_ACTIVE_STOCK_CARD", next.name)
    }
    private fun start(next: Phase, where: Locator) {
        phase = next
        locator = where
    }

    private data class Seed(
        val name: String, val spec: String, val unit: String, val enUnit: String,
        val quantity: Double, val qtyText: String, val path: String,
        val low: Boolean = false, val expiry: Boolean = false,
        val id: Long = 0L, val category: Long = 0L, val record: Long = 0L
    ) {
        val partial: Boolean get() = unit == "克" && quantity == 2.5
    }

    private fun seeds() = listOf(
        Seed("QA Twin", "Bottle A", "瓶", "bottle", 5.0, "5", "服装/上装/T恤"),
        Seed("QA Twin", "Pack B", "包", "pack", 3.0, "3", "食品/零食/饼干糕点"),
        Seed("QA Tube", "Tube", "支", "tube", 5.0, "5", "美妆个护/护肤/精华"),
        Seed("QA Gram", "Partial", "克", "g", 2.5, "2.5", "食品/调味/酱料", low = true),
        Seed("QA Piece", "Piece", "件", "pcs", 3.0, "3", "服装/上装/衬衫"),
        Seed("QA Single", "Single", "个", "pc", 5.0, "5", "服装/上装/卫衣"),
        Seed("QA Box", "Box", "盒", "box", 3.0, "3", "食品/零食/坚果糖果"),
        Seed("QA Bag", "Bag", "袋", "bag", 5.0, "5", "食品/主食/米面"),
        Seed("QA Expiry", "Liquid", "毫升", "ml", 30.0, "30", "食品/饮料/果汁", expiry = true)
    )
    private fun unit(row: Seed) = if (english) row.enUnit else row.unit
    private fun category(row: Seed): String = if (!english) row.path.replace("/", " · ") else when(row.path) {
        "服装/上装/T恤" -> "Clothing · Tops · T-Shirts"
        "食品/零食/饼干糕点" -> "Food · Snacks · Biscuits"
        "美妆个护/护肤/精华" -> "Beauty & Care · Skincare · Serum"
        "食品/调味/酱料" -> "Food · Condiments · Sauces"
        "服装/上装/衬衫" -> "Clothing · Tops · Shirts"
        "服装/上装/卫衣" -> "Clothing · Tops · Hoodies"
        "食品/零食/坚果糖果" -> "Food · Snacks · Nuts & Candy"
        "食品/主食/米面" -> "Food · Staples · Rice & Flour"
        "食品/饮料/果汁" -> "Food · Beverages · Juice"
        else -> error("unsupported synthetic category")
    }
    private fun subject(row: Seed) = label("${row.name}（${row.spec}）", "${row.name} (${row.spec})")
    private fun minus(row: Seed) = if (row.partial)
        label("出库 2.5 ${unit(row)}：${subject(row)}", "Remove 2.5 ${unit(row)}: ${subject(row)}")
    else label("减少库存：${subject(row)}", "Remove stock: ${subject(row)}")
    private fun plus(row: Seed) = label("增加库存：${subject(row)}", "Add stock: ${subject(row)}")
    private fun count(row: Seed) = label(
        "实盘盘点：${subject(row)}，账面数量 ${row.qtyText} ${unit(row)}",
        "Count physical stock: ${subject(row)}, recorded ${row.qtyText} ${unit(row)}"
    )
    private fun journal(row: Seed) = label(
        "查看流水：${row.name} (${row.spec})，商品 #${row.id}", "History: ${row.name} (${row.spec}), item #${row.id}"
    )

    private fun nodes(): List<SemanticsNode> =
        compose.onAllNodes(SemanticsMatcher("finite current semantics") { true }, useUnmergedTree = true)
            .fetchSemanticsNodes().filter { it.layoutInfo.isAttached && it.layoutInfo.isPlaced && !it.layoutInfo.isDeactivated }

    private fun tag(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.TestTag)
    private fun exactText(n: SemanticsNode, value: String) =
        n.config.getOrNull(SemanticsProperties.Text) == listOf(AnnotatedString(value))
    private fun exactDesc(n: SemanticsNode, value: String) =
        n.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(value)
    private fun clicks(n: SemanticsNode) = n.config.getOrNull(SemanticsActions.OnClick) != null
    private fun enabled(n: SemanticsNode) =
        n.config.getOrNull(SemanticsProperties.Disabled) == null
    private fun roleButton(n: SemanticsNode) =
        n.config.getOrNull(SemanticsProperties.Role) == Role.Button

    // LayoutInfo (not flattened semantics parent) is the physical chain from the
    // exact published SemanticsNode. Refuse detached, unplaced or repeated IDs.
    private fun chain(n: SemanticsNode): List<LayoutInfo> {
        val out = mutableListOf<LayoutInfo>()
        var p: LayoutInfo? = n.layoutInfo
        requireAt(Locator.ANCESTOR, n.layoutInfo.semanticsId == n.id)
        while (p != null) {
            val current = p
            requireAt(Locator.ANCESTOR, out.size < 64 && current.isAttached && current.isPlaced && !current.isDeactivated &&
                out.none { it === current || it.semanticsId == current.semanticsId })
            out.add(current)
            p = current.parentInfo
        }
        return out
    }
    private fun contains(parent: LayoutInfo, child: SemanticsNode): Boolean =
        chain(child).any { it === parent && it.semanticsId == parent.semanticsId }
    private fun contains(parent: SemanticsNode, child: SemanticsNode): Boolean =
        contains(parent.layoutInfo, child)

    private fun one(all: List<SemanticsNode>, where: Locator, predicate: (SemanticsNode) -> Boolean): SemanticsNode {
        val found = all.filter(predicate)
        requireAt(where, found.size == 1)
        return found.single()
    }
    private fun raw(n: SemanticsNode): Rect {
        requireAt(Locator.GEOMETRY, n.layoutInfo.isAttached && n.layoutInfo.isPlaced)
        val p = n.positionInRoot
        return Rect(p.x, p.y, p.x + n.size.width, p.y + n.size.height)
    }
    private fun valid(r: Rect) = listOf(r.left, r.top, r.right, r.bottom).all { it.isFinite() } &&
        r.width > 0f && r.height > 0f
    private fun inside(inner: Rect, outer: Rect) = valid(inner) && valid(outer) &&
        inner.left >= outer.left - 1f && inner.right <= outer.right + 1f &&
        inner.top >= outer.top - 1f && inner.bottom <= outer.bottom + 1f
    private fun sameRect(a: Rect, b: Rect) = valid(a) && valid(b) &&
        abs(a.left-b.left) <= 1f && abs(a.right-b.right) <= 1f &&
        abs(a.top-b.top) <= 1f && abs(a.bottom-b.bottom) <= 1f
    private fun disjoint(a: Rect, b: Rect) =
        a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top
    private fun rootRect(n: SemanticsNode): Rect = chain(n).last().coordinates.boundsInRoot()
    private fun minTarget(n: SemanticsNode): Float = ceil(48f * n.layoutInfo.density.density)
    private fun targetSize(n: SemanticsNode) = valid(raw(n)) &&
        raw(n).width >= minTarget(n) && raw(n).height >= minTarget(n)
    private fun physicalRaw(info: LayoutInfo): Rect {
        requireAt(Locator.GEOMETRY,info.isAttached&&info.isPlaced&&!info.isDeactivated&&info.coordinates.isAttached)
        val p=info.coordinates.positionInRoot()
        val size=info.coordinates.size
        return Rect(p.x,p.y,p.x+size.width,p.y+size.height)
    }
    private fun fullyReachable(n: SemanticsNode, viewport: Rect, strictMin: Boolean = true): Boolean {
        val shown=n.boundsInRoot
        val touch=n.touchBoundsInRoot
        return (!strictMin || targetSize(n)) && sameRect(raw(n),shown) && inside(shown,viewport) &&
            valid(touch)&&inside(touch,viewport)&&
            (!strictMin || (inside(touch,raw(n))&&touch.width>=minTarget(n)&&touch.height>=minTarget(n)))
    }
    private data class AndroidRoot(val windowId: Int, val root: AccessibilityNodeInfo)
    private data class WindowProof(
        val android: AndroidRoot, val composeRoot: LayoutInfo,
        val dialog: LayoutInfo?, val scope: LayoutInfo?
    )

    // Exact active AND focused application window. Package alone, a Compose
    // IsDialog flag alone, IME/system windows or a second focus cannot admit input.
    private fun ownedAndroidRoot(): AndroidRoot {
        locator=Locator.ROOT
        val windows=automation.windows.filter { it.isActive || it.isFocused }
        requireAt(Locator.ROOT,windows.size==1)
        val window=windows.single()
        requireAt(Locator.ROOT,window.isActive && window.isFocused &&
            window.type==AccessibilityWindowInfo.TYPE_APPLICATION)
        val root=checkNotNull(automation.rootInActiveWindow)
        val windowRoot=checkNotNull(window.root)
        requireAt(Locator.ROOT,window.id>=0 && root.windowId==window.id &&
            windowRoot.windowId==window.id && root==windowRoot &&
            root.packageName?.toString()==targetPackage &&
            windowRoot.packageName?.toString()==targetPackage && root.isVisibleToUser && windowRoot.isVisibleToUser)
        return AndroidRoot(window.id,root)
    }

    private fun decorMatches(root: AndroidRoot, focused: Boolean) {
        requireAt(Locator.ROOT,scenario.state==Lifecycle.State.RESUMED)
        scenario.onActivity { activity ->
            val decor=activity.window.decorView
            val node=decor.createAccessibilityNodeInfo()
            requireAt(Locator.ROOT,activity===activityIdentity &&
                activity.javaClass==MainActivity::class.java &&
                activity.lifecycle.currentState==Lifecycle.State.RESUMED &&
                !activity.isFinishing && !activity.isDestroyed &&
                decor.isAttachedToWindow && decor.isShown && decor.visibility==View.VISIBLE &&
                decor.windowToken!=null && node.packageName?.toString()==targetPackage &&
                node.windowId>=0 && (if(focused) decor.hasWindowFocus() && node.windowId==root.windowId
                else !decor.hasWindowFocus() && node.windowId==appWindow && node.windowId!=root.windowId))
        }
        requireAt(Locator.ROOT,scenario.state==Lifecycle.State.RESUMED)
    }
    private fun establishAppWindow() {
        requireAt(Locator.ROOT,appWindow == -1)
        val root=ownedAndroidRoot()
        decorMatches(root,true)
        val fresh=ownedAndroidRoot()
        requireAt(Locator.ROOT,root.windowId==fresh.windowId && root.root==fresh.root)
        appWindow=root.windowId
    }

    private fun proveWindow(target: SemanticsNode?, modal: Modal? = null): WindowProof {
        val first=ownedAndroidRoot()
        val all=nodes()
        val dialogs=all.filter { it.config.getOrNull(SemanticsProperties.IsDialog)!=null }
        val dialog: SemanticsNode?
        val scope: SemanticsNode?
        val composeRoot: LayoutInfo
        if(modal==null) {
            requireAt(Locator.ROOT,first.windowId==appWindow && dialogs.isEmpty())
            decorMatches(first,true)
            val roots=all.map{chain(it).last()}.distinctBy{it.semanticsId}
            requireAt(Locator.ROOT,roots.size==1 && all.all{chain(it).last()===roots.single()})
            composeRoot=roots.single()
            dialog=null; scope=null
        } else {
            requireAt(Locator.ROOT,first.windowId!=appWindow && dialogs.size==1)
            decorMatches(first,false)
            val currentDialog=dialogs.single()
            val currentScope=one(all,Locator.ROOT){tag(it)==modal.scopeTag && contains(currentDialog,it)}
            dialog=currentDialog; scope=currentScope
            composeRoot=chain(currentDialog).last()
            requireAt(Locator.ROOT,chain(currentScope).last()===composeRoot)
        }
        if(target!=null) {
            requireAt(Locator.ROOT,chain(target).last()===composeRoot &&
                (dialog==null || contains(dialog,target)))
        }
        val fresh=ownedAndroidRoot()
        requireAt(Locator.ROOT,first.windowId==fresh.windowId && first.root==fresh.root)
        return WindowProof(fresh,composeRoot,dialog?.layoutInfo,scope?.layoutInfo)
    }
    private fun sameWindow(a: WindowProof,b: WindowProof) {
        requireAt(Locator.ROOT,a.android.windowId==b.android.windowId && a.android.root==b.android.root &&
            a.composeRoot===b.composeRoot && a.composeRoot.semanticsId==b.composeRoot.semanticsId &&
            a.dialog===b.dialog && a.scope===b.scope)
    }
    private fun liveRoot() { proveWindow(null) }

    private fun interaction(n: SemanticsNode): SemanticsNodeInteraction =
        compose.onNode(SemanticsMatcher("exact current physical node") {
            it.id == n.id && it.layoutInfo === n.layoutInfo && it.layoutInfo.isAttached && it.layoutInfo.isPlaced && !it.layoutInfo.isDeactivated
        }, useUnmergedTree = true)

    private fun tap(n: SemanticsNode, viewport: Rect, where: Locator, strictMin: Boolean = true,
                    modal: Modal? = null, physicalOwner: LayoutInfo? = null) {
        val before=proveWindow(n,modal)
        val current=nodes()
        val same=one(current,where){it.id==n.id && it.layoutInfo===n.layoutInfo}
        val fresh=proveWindow(same,modal)
        sameWindow(before,fresh)
        val root=rootRect(same)
        val freshViewport=if(sameRect(viewport,root)) root else one(current,Locator.LIST){
            contains(it,same)&&sameRect(it.boundsInRoot,viewport)&&
                it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)!=null &&
                it.config.getOrNull(SemanticsActions.ScrollBy)!=null
        }.boundsInRoot
        requireAt(where,clicks(same)&&enabled(same)&&fullyReachable(same,freshViewport,strictMin) &&
            (physicalOwner==null || (contains(physicalOwner,same)&&inside(same.touchBoundsInRoot,physicalRaw(physicalOwner)))))
        interaction(same).performTouchInput { click(center) }
        compose.waitForIdle()
        // A tap may deliberately open/close a modal. The caller must verify its
        // exact expected new scope before any subsequent action.
    }

    private fun scrollNode(all: List<SemanticsNode>, tagValue: String?): SemanticsNode =
        one(all, Locator.LIST) { n ->
            (tagValue == null || tag(n) == tagValue) &&
                n.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null &&
                n.config.getOrNull(SemanticsActions.ScrollBy) != null
        }
    private fun scrollValue(n: SemanticsNode): Float =
        compose.runOnIdle {
            val v = n.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.value?.invoke()
            requireAt(Locator.SCROLL, v != null && v.isFinite())
            checkNotNull(v)
        }
    private fun modalForList(tagValue: String?): Modal? = when(tagValue) {
        null -> null
        "hierarchy-picker.list" -> Modal.HIERARCHY
        "item-journal.list" -> Modal.JOURNAL
        else -> error("unrecognized synthetic scroll scope")
    }
    private fun swipe(tagValue: String?, forward: Boolean): Boolean {
        val modal=modalForList(tagValue)
        val n=scrollNode(nodes(),tagValue)
        val first=proveWindow(n,modal)
        val same=scrollNode(nodes(),tagValue)
        requireAt(Locator.LIST,same.id==n.id && same.layoutInfo===n.layoutInfo)
        sameWindow(first,proveWindow(same,modal))
        requireAt(Locator.LIST,valid(same.boundsInRoot)&&inside(same.boundsInRoot,rootRect(same)))
        val before=scrollValue(same)
        interaction(same).performTouchInput { if(forward) swipeUp(durationMillis=350) else swipeDown(durationMillis=350) }
        compose.waitForIdle()
        val afterNode=scrollNode(nodes(),tagValue)
        requireAt(Locator.LIST,afterNode.id==same.id && afterNode.layoutInfo===same.layoutInfo)
        sameWindow(first,proveWindow(afterNode,modal))
        val after=scrollValue(afterNode)
        return abs(after-before)>0.0001f
    }
    private fun seek(tagValue: String? = null, where: Locator, ready: (List<SemanticsNode>) -> Boolean) {
        locator = where
        for (direction in listOf(true, false)) {
            for (attempt in 0 until 24) {
                compose.waitForIdle()
                if (ready(nodes())) return
                if (!swipe(tagValue, direction)) break
            }
        }
        requireAt(where, ready(nodes()))
    }

    private data class Card(
        val card: SemanticsNode, val identity: SemanticsNode, val minus: SemanticsNode,
        val count: SemanticsNode, val plus: SemanticsNode, val journal: SemanticsNode,
        val name: SemanticsNode, val spec: SemanticsNode, val unit: SemanticsNode,
        val category: SemanticsNode, val viewport: Rect, val physicalRow: LayoutInfo
    ) {
        fun actions() = listOf(identity, minus, count, plus, journal)
    }
    private fun card(all: List<SemanticsNode>, row: Seed, profile: Profile): Card = compose.runOnIdle {
        val countNode = one(all, Locator.COUNT) { tag(it) == "physical-count.entry.${row.id}" }
        val cardNode = one(all, Locator.CARD) {
            tag(it) == "active-stock.layout.${profile.branch}" && contains(it, countNode)
        }
        val local = all.filter { contains(cardNode, it) }
        val nameNode = one(local, Locator.NAME) { exactText(it, row.name) }
        val specNode = one(local, Locator.SPEC) { exactText(it, row.spec) }
        val categoryNode = one(local, Locator.CATEGORY) { exactText(it, category(row)) }
        val identity = one(local, Locator.IDENTITY) {
            clicks(it) && contains(it, nameNode) && contains(it, specNode) && contains(it,categoryNode) &&
                !contains(it, countNode)
        }
        val minusNode = one(local, Locator.MINUS) { exactDesc(it, minus(row)) && clicks(it) }
        val plusNode = one(local, Locator.PLUS) { exactDesc(it, plus(row)) && clicks(it) }
        val unitNode = one(local, Locator.UNIT) { exactText(it, unit(row)) && !clicks(it) }
        val countGroup = chain(unitNode).firstOrNull { contains(it, countNode) }
        requireAt(Locator.UNIT, countGroup != null && countGroup !== cardNode.layoutInfo &&
            !contains(checkNotNull(countGroup), minusNode) && !contains(countGroup, plusNode) &&
            !contains(countGroup, identity))
        val journalNode = one(all, Locator.JOURNAL) { tag(it) == "item-journal.open.${row.id}" }
        requireAt(Locator.JOURNAL, exactDesc(journalNode, journal(row)) && clicks(journalNode) &&
            !contains(cardNode, journalNode))
        val group = chain(cardNode).firstOrNull { contains(it, journalNode) }
        requireAt(Locator.ANCESTOR, group != null && group !== cardNode.layoutInfo)
        val owner = checkNotNull(group)
        requireAt(Locator.ANCESTOR, all.count { tag(it)?.startsWith("active-stock.layout.") == true &&
            contains(owner, it) } == 1 &&
            all.count { tag(it)?.startsWith("item-journal.open.") == true && contains(owner, it) } == 1)
        val list = scrollNode(all, null)
        requireAt(Locator.ANCESTOR, contains(list, cardNode) && contains(list, journalNode))
        requireAt(Locator.COUNT, exactDesc(countNode, count(row)) && clicks(countNode) && enabled(countNode) &&
            roleButton(countNode))
        requireAt(Locator.MINUS, enabled(minusNode) && roleButton(minusNode))
        requireAt(Locator.PLUS, enabled(plusNode) && roleButton(plusNode))
        requireAt(Locator.JOURNAL, enabled(journalNode))
        requireAt(Locator.IDENTITY, enabled(identity))
        Card(cardNode, identity, minusNode, countNode, plusNode, journalNode, nameNode,
            specNode, unitNode, categoryNode, list.boundsInRoot,owner)
    }
    private fun cardExists(all: List<SemanticsNode>, row: Seed): Boolean =
        all.count { tag(it) == "physical-count.entry.${row.id}" } == 1
    private fun seekCard(row: Seed, profile: Profile): Card {
        seek(where = Locator.CARD) { cardExists(it,row) }
        return card(nodes(),row,profile)
    }
    private fun actionOwner(c: Card,n: SemanticsNode): LayoutInfo =
        if(n.id==c.journal.id) c.physicalRow else c.card.layoutInfo
    private fun cardReachable(c: Card,n: SemanticsNode): Boolean =
        fullyReachable(n,c.viewport) && contains(actionOwner(c,n),n) &&
            inside(n.touchBoundsInRoot,if(n.id==c.journal.id)physicalRaw(c.physicalRow) else raw(c.card))
    private fun seekTarget(row: Seed, profile: Profile, pick: (Card) -> SemanticsNode): Card {
        seek(where = Locator.GEOMETRY) { all ->
            if (!cardExists(all,row)) false else {
                val c = card(all,row,profile)
                cardReachable(c,pick(c))
            }
        }
        return card(nodes(),row,profile)
    }
    private fun measured(c: Card, profile: Profile) = compose.runOnIdle {
        val w = c.card.size.width / c.card.layoutInfo.density.density
        val f = c.card.layoutInfo.density.fontScale
        val branch = when {
            !w.isFinite() || !f.isFinite() || w < 48f || f <= 0f -> "unsupported"
            w >= 380f && f < 1.3f -> "normal"
            w >= 220f && f < 1.8f -> "compact"
            else -> "stacked"
        }
        requireAt(Locator.PROFILE, f.toRawBits() == profile.font.toRawBits() && branch == profile.branch &&
            sameRect(Rect(raw(c.card).left,c.card.boundsInRoot.top,raw(c.card).right,c.card.boundsInRoot.bottom),
                c.card.boundsInRoot))
        val actions=c.actions()
        val boxes=actions.map{raw(it)}
        val rowBounds=physicalRaw(c.physicalRow)
        requireAt(Locator.GEOMETRY,actions.all{targetSize(it)} &&
            inside(raw(c.card),rowBounds)&&inside(boxes[4],rowBounds))
        val touches=actions.mapIndexed { i,n ->
            val shown=n.boundsInRoot
            val touch=n.touchBoundsInRoot
            val visible=valid(shown)&&!disjoint(shown,c.viewport)
            if(visible||valid(touch)) {
                val ownerBounds=if(i==4)rowBounds else raw(c.card)
                requireAt(Locator.GEOMETRY,valid(touch)&&inside(touch,boxes[i])&&
                    inside(touch,ownerBounds)&&inside(touch,c.viewport))
                touch
            } else null
        }
        for(i in boxes.indices) for(j in i+1 until boxes.size) {
            requireAt(Locator.GEOMETRY,disjoint(boxes[i],boxes[j]))
            val a=touches[i];val b=touches[j]
            if(a!=null&&b!=null)requireAt(Locator.GEOMETRY,disjoint(a,b))
        }
        requireAt(Locator.GEOMETRY,boxes.take(4).all{inside(it,raw(c.card))}&&
            boxes[4].top>=raw(c.card).bottom)
        val identity = boxes[0]; val minus = boxes[1]; val count = boxes[2]; val plus = boxes[3]
        when (branch) {
            "normal" -> requireAt(Locator.GEOMETRY, identity.right <= minus.left &&
                minus.right <= count.left && count.right <= plus.left)
            "compact" -> requireAt(Locator.GEOMETRY, identity.bottom <= minOf(minus.top,count.top,plus.top) &&
                minus.right <= count.left && count.right <= plus.left)
            "stacked" -> requireAt(Locator.GEOMETRY, identity.bottom <= minus.top &&
                minus.bottom <= count.top && count.bottom <= plus.top)
            else -> requireAt(Locator.GEOMETRY,false)
        }
    }

    // This is a conservative coherent semantic text-layout witness only.
    // Missing/ambiguous/reconstructed mismatch is HOLD, not a glyph or paint claim.
    private data class TextFrame(
        val id:Int,val layout:LayoutInfo,val raw:Rect,val clipped:Rect,
        val width:Int,val height:Int,val densityBits:Int,val fontBits:Int,
        val direction:androidx.compose.ui.unit.LayoutDirection
    )
    private fun textFrame(n:SemanticsNode):TextFrame {
        val info=n.layoutInfo
        requireAt(Locator.TEXT_COHERENCE,info.isAttached&&info.isPlaced&&!info.isDeactivated &&
            info.semanticsId==n.id)
        return TextFrame(n.id,info,raw(n),n.boundsInRoot,n.size.width,n.size.height,
            info.density.density.toRawBits(),info.density.fontScale.toRawBits(),info.layoutDirection)
    }
    private fun sameFrame(a:TextFrame,b:TextFrame)=a.id==b.id&&a.layout===b.layout&&a.raw==b.raw&&
        a.clipped==b.clipped&&a.width==b.width&&a.height==b.height&&a.densityBits==b.densityBits&&
        a.fontBits==b.fontBits&&a.direction==b.direction
    private fun originalText(n:SemanticsNode,expected:String)=exactText(n,expected)&&
        n.config.getOrNull(SemanticsProperties.TextSubstitution)==null &&
        n.config.getOrNull(SemanticsProperties.IsShowingTextSubstitution)!=true

    private fun textCoherent(n:SemanticsNode,expected:String,viewport:Rect,maxLines:Int,fillWidth:Boolean=true) {
        val firstWindow=proveWindow(n)
        val still=one(nodes(),Locator.TEXT_COHERENCE){it.id==n.id&&it.layoutInfo===n.layoutInfo}
        sameWindow(firstWindow,proveWindow(still))
        val witness=compose.runOnIdle {
            val before=textFrame(still)
            requireAt(Locator.TEXT_COHERENCE,originalText(still,expected)&&
                sameRect(before.raw,before.clipped)&&inside(before.clipped,viewport))
            val results=mutableListOf<TextLayoutResult>()
            val action=still.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action
            requireAt(Locator.TEXT_COHERENCE,action!=null&&action.invoke(results)&&results.size==1)
            val r=results.single()
            val input=r.layoutInput
            val constraints=input.constraints
            requireAt(Locator.TEXT_COHERENCE,input.text==AnnotatedString(expected)&&
                r.size.width==before.width&&r.size.height==before.height&&
                input.density.density.toRawBits()==before.densityBits&&
                input.density.fontScale.toRawBits()==before.fontBits&&input.layoutDirection==before.direction&&
                constraints.hasBoundedWidth&&constraints.minWidth<=before.width&&constraints.maxWidth>=before.width&&
                (!fillWidth||constraints.maxWidth==before.width)&&constraints.minHeight<=before.height&&
                (!constraints.hasBoundedHeight||constraints.maxHeight>=before.height)&&
                input.softWrap&&input.maxLines==maxLines&&input.placeholders.isEmpty()&&
                r.lineCount in 1..maxLines&&!r.hasVisualOverflow&&(0 until r.lineCount).none{r.isLineEllipsized(it)})
            var logicalEnd=0
            for(line in 0 until r.lineCount) {
                val start=r.getLineStart(line)
                val end=r.getLineEnd(line,visibleEnd=false)
                val visibleEnd=r.getLineEnd(line,visibleEnd=true)
                requireAt(Locator.TEXT_COHERENCE,start==logicalEnd&&start<=visibleEnd&&visibleEnd<=end&&
                    end<=expected.length&&expected.substring(visibleEnd,end).all{it.isWhitespace()})
                logicalEnd=end
                val left=r.getLineLeft(line);val right=r.getLineRight(line)
                val top=r.getLineTop(line);val bottom=r.getLineBottom(line)
                requireAt(Locator.TEXT_COHERENCE,listOf(left,right,top,bottom).all{it.isFinite()}&&
                    left>=-1f&&right<=before.width+1f&&top>=-1f&&bottom<=before.height+1f)
            }
            // Compose documents that visibleEnd excludes trailing whitespace,
            // linefeed and ellipsized characters; ellipsis is already refused.
            requireAt(Locator.TEXT_COHERENCE,logicalEnd==expected.length&&
                r.getLineEnd(r.lineCount-1,visibleEnd=true)==expected.trimEnd().length&&
                originalText(still,expected)&&sameFrame(before,textFrame(still)))
            before
        }
        val after=one(nodes(),Locator.TEXT_COHERENCE){it.id==still.id&&it.layoutInfo===still.layoutInfo}
        sameWindow(firstWindow,proveWindow(after))
        compose.runOnIdle {
            requireAt(Locator.TEXT_COHERENCE,originalText(after,expected)&&sameFrame(witness,textFrame(after)))
        }
    }
    private fun seekText(row: Seed, profile: Profile, pick: (Card) -> SemanticsNode, expected: String) {
        seek(where = Locator.TEXT_COHERENCE) { all ->
            if (!cardExists(all,row)) false else {
                val c=card(all,row,profile); val n=pick(c)
                sameRect(raw(n),n.boundsInRoot) && inside(n.boundsInRoot,c.viewport)
            }
        }
        val c=card(nodes(),row,profile)
        textCoherent(pick(c),expected,c.viewport,2)
    }

    private fun waitReady(rows: List<Seed>, zero: Seed, selected: Long? = null) {
        locator=Locator.READY
        compose.waitUntil(20_000) {
            val state=vm.inventory.value
            state.ownsVisibleRows && !state.loading && state.launchExpiryDecision==LaunchExpiryDecision.RESOLVED &&
                state.expiredDialogShown && state.expiredOnLaunch.isEmpty() &&
                state.hierarchySelection?.selectedId==selected &&
                state.items.map { it.id }.toSet()==rows.map { it.id }.toSet() &&
                (selected != null || state.usedUp.map { it.id }.toSet()==setOf(zero.id)) &&
                vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable &&
                I18n.lang==(if (english) Lang.EN else Lang.ZH)
        }
        liveRoot()
        val all=nodes()
        val tabText=one(all,Locator.READY){exactText(it,label("库存","Inventory"))}
        one(all,Locator.READY){it.config.getOrNull(SemanticsProperties.Role)==Role.Tab &&
            it.config.getOrNull(SemanticsProperties.Selected)==true && contains(it,tabText)}
    }

    private fun distinctOwnedText(parent:SemanticsNode,child:SemanticsNode,value:String):Boolean =
        contains(parent,child)&&exactText(child,value)&&valid(raw(child))
    private fun exactTag(value: String, where: Locator): SemanticsNode =
        one(nodes(),where) { tag(it)==value }
    private fun exactTextNode(value: String, where: Locator): SemanticsNode =
        one(nodes(),where) { exactText(it,value) }
    private fun taggedTap(value: String, where: Locator, modalList: String? = null) {
        if (modalList != null) seek(modalList,where) { all ->
            val found=all.filter { tag(it)==value }
            found.size==1 && fullyReachable(found.single(),scrollNode(all,modalList).boundsInRoot,false)
        }
        val n=exactTag(value,where)
        val modal=when {
            value=="physical-count.close" -> Modal.COUNT
            value=="item-journal.close" -> Modal.JOURNAL
            value.startsWith("hierarchy-picker.choose.") || value=="hierarchy-picker.clear" -> Modal.HIERARCHY
            value=="hierarchy-picker.open" -> null
            else -> error("unrecognized synthetic tap scope")
        }
        tap(n,if(modalList==null) rootRect(n) else scrollNode(nodes(),modalList).boundsInRoot,where,false,modal)
    }

    @Test fun actualActiveCardWideEn() = exercise(Profile.WIDE,true)
    @Test fun actualActiveCardWideZh() = exercise(Profile.WIDE,false)
    @Test fun actualActiveCardRegularEn() = exercise(Profile.REGULAR,true)
    @Test fun actualActiveCardRegularZh() = exercise(Profile.REGULAR,false)
    @Test fun actualActiveCardLargeTextEn() = exercise(Profile.LARGE_TEXT,true)
    @Test fun actualActiveCardLargeTextZh() = exercise(Profile.LARGE_TEXT,false)
    @Test fun actualActiveCardNarrowEn() = exercise(Profile.NARROW,true)
    @Test fun actualActiveCardNarrowZh() = exercise(Profile.NARROW,false)

    private fun exercise(profile: Profile, en: Boolean) {
        english=en
        try {
            val inst=InstrumentationRegistry.getInstrumentation()
            val args=InstrumentationRegistry.getArguments()
            val context=inst.targetContext
            requireAt(Locator.GUARD,args.getString("disposableEmulator")=="true" &&
                args.getString("activeCardSynthetic")=="true" && args.getString("activeCardProfile")==profile.name &&
                args.getString("activeCardLocale")== (if (en) "en" else "zh"))
            requireAt(Locator.GUARD,Build.VERSION.SDK_INT==34 && Build.HARDWARE=="ranchu" &&
                Build.MODEL=="sdk_gphone64_x86_64" &&
                Build.FINGERPRINT=="google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
                context.packageName=="cn.levanll.inventory.next" &&
                inst.context.packageName=="cn.levanll.inventory.next.test" &&
                (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            val dbFile=context.getDatabasePath("inventory.db")
            requireAt(Locator.GUARD,listOf(dbFile,File(dbFile.path+"-wal"),File(dbFile.path+"-shm"),File(dbFile.path+"-journal"))
                .none { it.exists() })
            val prefsDir=File(context.applicationInfo.dataDir,"shared_prefs")
            fun prefsSnapshot(): Map<String,List<Byte>> {
                if (!prefsDir.exists()) return emptyMap()
                requireAt(Locator.PREFERENCES,prefsDir.isDirectory && !java.nio.file.Files.isSymbolicLink(prefsDir.toPath()) &&
                    prefsDir.canonicalFile.parentFile==File(context.applicationInfo.dataDir).canonicalFile)
                val files=checkNotNull(prefsDir.listFiles())
                requireAt(Locator.PREFERENCES,files.size<=16 && files.all {
                    it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) &&
                        it.canonicalFile.parentFile==prefsDir.canonicalFile && it.length()<=65536L &&
                        it.name.matches(Regex("[A-Za-z0-9_.-]+"))
                })
                return files.associate { it.name to it.readBytes().toList() }
            }
            val beforePrefs=prefsSnapshot()
            val pref=context.getSharedPreferences("i18n",android.content.Context.MODE_PRIVATE)
            requireAt(Locator.PREFERENCES,pref.all.isEmpty() && beforePrefs.keys.none { it=="i18n.xml" })
            requireAt(Locator.PREFERENCES,pref.edit().putString("lang",if(en)"en" else "zh").commit())
            requireAt(Locator.PREFERENCES,pref.all==mapOf("lang" to (if(en)"en" else "zh")))
            val expectedPrefs=prefsSnapshot()
            requireAt(Locator.PREFERENCES,expectedPrefs.filterKeys { it!="i18n.xml" }==beforePrefs)
            val db=AppDatabase.get(context)
            val service=InventoryService(db)
            val seedTime=System.currentTimeMillis()
            val rows=runBlocking(Dispatchers.IO) {
                SeedData.ensureSeeded(db)
                seeds().map { seed ->
                    val category=checkNotNull(SeedData.resolvePath(db.categoryDao(),seed.path))
                    val made=service.inbound(InboundInput(seed.name,seed.spec,seed.unit,seed.quantity,category,
                        lowThreshold=if(seed.low)5.0 else 0.0,expiryEnabled=seed.expiry,
                        productionDate=if(seed.expiry)startOfDay(seedTime) else null,
                        shelfLifeDays=if(seed.expiry)30 else null))
                    val actual=checkNotNull(db.itemDao().getById(made.itemId))
                    check(actual.name==seed.name && actual.spec==seed.spec && actual.unit==seed.unit &&
                        actual.quantity==seed.quantity && actual.categoryId==category && made.quantityAfter==seed.quantity)
                    val record=db.recordDao().listByItem(made.itemId,5).single()
                    check(record.id==made.recordId&&record.itemId==made.itemId&&record.type==RecType.IN&&
                        record.beforeQty==0.0&&record.delta==seed.quantity&&record.afterQty==seed.quantity&&
                        record.reason==null&&record.revertedBy==null)
                    seed.copy(id=made.itemId,category=category,record=made.recordId)
                }
            }
            val zero=runBlocking(Dispatchers.IO) {
                val category=checkNotNull(SeedData.resolvePath(db.categoryDao(),"食品/主食/速食"))
                val made=service.inbound(InboundInput("QA Used","Zero","件",1.0,category))
                check(service.adjustQuantity(made.itemId,-1.0)==0.0)
                Seed("QA Used","Zero","件","pcs",0.0,"0","食品/主食/速食",id=made.itemId,category=category,record=made.recordId)
            }
            requireAt(Locator.SEED,rows.size==9 && (rows.map { it.id }+zero.id).toSet().size==10)
            val at=System.currentTimeMillis()
            fun snapshot()=runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-active-card",at) }
            fun schema()=runBlocking(Dispatchers.IO) {
                val out=mutableListOf<List<String?>>()
                val sql=db.openHelper.readableDatabase
                sql.query("SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY type,name").use { c ->
                    while(c.moveToNext()) out.add((0 until c.columnCount).map { if(c.isNull(it)) null else c.getString(it) })
                }
                sql.query("PRAGMA user_version").use { c -> check(c.moveToFirst()); out.add(listOf("version",c.getString(0))); check(!c.moveToNext()) }
                sql.query("PRAGMA integrity_check").use { c -> check(c.moveToFirst() && c.getString(0)=="ok" && !c.moveToNext()) }
                out.toList()
            }
            val baseline=snapshot(); val baselineSchema=schema()
            fun unchanged() {
                requireAt(Locator.SNAPSHOT,baseline.contentEquals(snapshot()) && baselineSchema==schema() &&
                    expectedPrefs==prefsSnapshot())
            }
            start(Phase.PROFILE_ACTIVITY_REAL,Locator.ACTIVITY)
            automation=inst.uiAutomation
            val oldFlags=automation.serviceInfo.flags
            val requestedFlags=oldFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            try {
                val enabledInfo=automation.serviceInfo
                enabledInfo.flags=requestedFlags
                automation.serviceInfo=enabledInfo
                requireAt(Locator.ROOT,automation.serviceInfo.flags==requestedFlags)
                ActivityScenario.launch(MainActivity::class.java).use { launched ->
                    scenario=launched
                    scenario.onActivity { a ->
                        activityIdentity=a
                        val config=a.resources.configuration
                        requireAt(Locator.PROFILE, config.screenWidthDp==profile.width &&
                            a.resources.displayMetrics.densityDpi==320 &&
                            config.fontScale.toRawBits()==profile.font.toRawBits() &&
                            config.orientation==android.content.res.Configuration.ORIENTATION_PORTRAIT)
                        vm=ViewModelProvider(a)[MainViewModel::class.java]
                    }
                    establishAppWindow()
                    waitReady(rows,zero)
                    mark(Phase.PROFILE_ACTIVITY_REAL)
                    start(Phase.SYNTHETIC_BASELINE_READY,Locator.BASELINE)
                    unchanged()
                    mark(Phase.SYNTHETIC_BASELINE_READY)

                    start(Phase.MEASURED_ACTIVE_BRANCH,Locator.CARD)
                    rows.forEach { row -> measured(seekCard(row,profile),profile) }
                    mark(Phase.MEASURED_ACTIVE_BRANCH)
                    start(Phase.ALL_NINE_ACTIVE_TARGETS_DISJOINT,Locator.GEOMETRY)
                    rows.forEach { row ->
                        measured(seekCard(row,profile),profile)
                        listOf<(Card)->SemanticsNode>({it.identity},{it.minus},{it.count},{it.plus},{it.journal}).forEach { pick ->
                            val c=seekTarget(row,profile,pick)
                            requireAt(Locator.GEOMETRY,cardReachable(c,pick(c)))
                        }
                    }
                    mark(Phase.ALL_NINE_ACTIVE_TARGETS_DISJOINT)
                    start(Phase.ALL_NINE_CANONICAL_UNIT_SEMANTICS,Locator.TEXT_COHERENCE)
                    rows.forEach { row ->
                        seekText(row,profile,{it.name},row.name)
                        seekText(row,profile,{it.spec},row.spec)
                        seekText(row,profile,{it.unit},unit(row))
                        seekText(row,profile,{it.category},category(row))
                    }
                    mark(Phase.ALL_NINE_CANONICAL_UNIT_SEMANTICS)
                    start(Phase.TWIN_SCOPE_LOW_EXPIRY_PARTIAL,Locator.LOW)
                    val gram=rows.first { it.low }; val exp=rows.first { it.expiry }
                    requireAt(Locator.SEED,rows[0].name==rows[1].name && rows[0].spec!=rows[1].spec &&
                        rows[0].category!=rows[1].category)
                    seekCard(gram,profile)
                    val lowText=label("偏低","Low")
                    seek(where=Locator.LOW){ all ->
                        if(!cardExists(all,gram)) false else {
                            val c=card(all,gram,profile)
                            val n=one(all,Locator.LOW){ exactText(it,lowText)&&contains(c.card,it) }
                            sameRect(raw(n),n.boundsInRoot)&&inside(n.boundsInRoot,c.viewport)
                        }
                    }
                    val gc=card(nodes(),gram,profile)
                    textCoherent(one(nodes(),Locator.LOW){exactText(it,lowText)&&contains(gc.card,it)},lowText,gc.viewport,2,false)
                    // Independent whole-day witness; do not assume an exact value across midnight.
                    val expiryAt=checkNotNull(vm.inventory.value.items.single { it.id==exp.id }.expiryAt)
                    val firstDays=(expiryAt-at)/86400000L
                    val lastDays=(expiryAt-System.currentTimeMillis())/86400000L
                    requireAt(Locator.EXPIRY,firstDays==lastDays && firstDays>7)
                    val expiryText=label("剩 ${firstDays} 天","${firstDays}d left")
                    seek(where=Locator.EXPIRY) { all ->
                        if (!cardExists(all,exp)) false else {
                            val c=card(all,exp,profile)
                            val n=one(all,Locator.EXPIRY){exactText(it,expiryText)&&contains(c.card,it)}
                            sameRect(raw(n),n.boundsInRoot)&&inside(n.boundsInRoot,c.viewport)
                        }
                    }
                    val ec=card(nodes(),exp,profile)
                    textCoherent(one(nodes(),Locator.EXPIRY){exactText(it,expiryText)&&contains(ec.card,it)},expiryText,ec.viewport,2,false)
                    mark(Phase.TWIN_SCOPE_LOW_EXPIRY_PARTIAL)

                    start(Phase.INBOUND_IDENTITY_CANCEL_UNCHANGED,Locator.INBOUND)
                    val b=rows[1]; val a=rows[0]
                    val bc=seekTarget(b,profile){it.identity}
                    tap(bc.identity,bc.viewport,Locator.IDENTITY,physicalOwner=bc.card.layoutInfo)
                    compose.waitUntil(20_000) {
                        val v=vm.inbound.value
                        !v.initializing && v.openError==null && v.existingItemId==b.id &&
                            v.name==b.name && v.spec==b.spec && v.unit==b.unit && !v.showScanner
                    }
                    val title=exactTextNode(label("入库","Add Stock"),Locator.INBOUND)
                    val allInbound=nodes()
                    val backIcon=one(allInbound,Locator.BACK){exactDesc(it,label("返回","Back"))}
                    val back=one(allInbound,Locator.BACK){clicks(it)&&contains(it,backIcon)}
                    val nameField=one(allInbound,Locator.INBOUND){it.config.getOrNull(SemanticsProperties.EditableText)==AnnotatedString(b.name)}
                    val specField=one(allInbound,Locator.INBOUND){it.config.getOrNull(SemanticsProperties.EditableText)==AnnotatedString(b.spec)}
                    val owner=chain(title).firstOrNull { contains(it,back)&&contains(it,nameField)&&contains(it,specField) }
                    requireAt(Locator.INBOUND,owner!=null && allInbound.none {
                        tag(it)?.startsWith("active-stock.layout.")==true && contains(checkNotNull(owner),it)
                    })
                    val unitNode=one(allInbound,Locator.UNIT){candidate ->
                        exactText(candidate,unit(b)) && contains(checkNotNull(owner),candidate) &&
                            allInbound.count { container ->
                                clicks(container) && contains(container,candidate) && contains(checkNotNull(owner),container) &&
                                    allInbound.count { arrow -> exactText(arrow,"▾") && contains(container,arrow) }==1
                            }==1
                    }
                    requireAt(Locator.UNIT,valid(raw(unitNode))&&contains(checkNotNull(owner),unitNode))
                    tap(back,rootRect(back),Locator.BACK,true)
                    compose.waitUntil(10_000){vm.inbound.value.existingItemId==null}
                    waitReady(rows,zero); unchanged()
                    mark(Phase.INBOUND_IDENTITY_CANCEL_UNCHANGED)

                    start(Phase.COUNT_PREVIEW_CANCEL_UNCHANGED,Locator.COUNT_DIALOG)
                    val ac=seekTarget(a,profile){it.count}
                    tap(ac.count,ac.viewport,Locator.COUNT,physicalOwner=ac.card.layoutInfo)
                    compose.waitUntil(20_000){
                        val v=vm.physicalCountDialog.value as? CountDialogState.Ready
                        v!=null && v.entry.id==a.id&&v.entry.name==a.name&&v.entry.spec==a.spec&&v.entry.unit==a.unit&&
                            v.preview.item.id==a.id&&v.preview.item.name==a.name&&v.preview.item.spec==a.spec&&
                            v.preview.item.unit==a.unit&&v.preview.item.quantityCents==500L&&
                            v.input.isEmpty()&&!v.canConfirm
                    }
                    val countDialog=exactTag("physical-count.dialog",Locator.COUNT_DIALOG)
                    val countProof=proveWindow(countDialog,Modal.COUNT)
                    val recorded=exactTag("physical-count.recorded",Locator.COUNT_DIALOG)
                    val countTarget=one(nodes(),Locator.COUNT_DIALOG){contains(countDialog,it)&&exactText(it,subject(a))}
                    val countConfirm=exactTag("physical-count.confirm",Locator.COUNT_DIALOG)
                    sameWindow(countProof,proveWindow(countConfirm,Modal.COUNT))
                    requireAt(Locator.COUNT_DIALOG,distinctOwnedText(countDialog,countTarget,subject(a))&&
                        contains(countDialog,recorded)&&exactText(recorded,label("账面数量：5 瓶","Recorded stock: 5 bottle"))&&
                        !enabled(countConfirm))
                    taggedTap("physical-count.close",Locator.COUNT_DIALOG)
                    compose.waitUntil(10_000){vm.physicalCountDialog.value==CountDialogState.Closed}
                    liveRoot(); unchanged()
                    mark(Phase.COUNT_PREVIEW_CANCEL_UNCHANGED)

                    start(Phase.JOURNAL_SCOPE_CLOSE_UNCHANGED,Locator.JOURNAL_DIALOG)
                    val bj=seekTarget(b,profile){it.journal}
                    tap(bj.journal,bj.viewport,Locator.JOURNAL,physicalOwner=bj.physicalRow)
                    compose.waitUntil(20_000){nodes().count{tag(it)=="item-journal.current.id"}==1}
                    val journalDialog=exactTag("item-journal.dialog",Locator.JOURNAL_DIALOG)
                    val journalProof=proveWindow(journalDialog,Modal.JOURNAL)
                    val currentId=exactTag("item-journal.current.id",Locator.JOURNAL_DIALOG)
                    val currentName=exactTag("item-journal.current.name",Locator.JOURNAL_DIALOG)
                    val currentSpec=exactTag("item-journal.current.spec",Locator.JOURNAL_DIALOG)
                    val currentQuantity=exactTag("item-journal.current.quantity",Locator.JOURNAL_DIALOG)
                    sameWindow(journalProof,proveWindow(currentId,Modal.JOURNAL))
                    requireAt(Locator.JOURNAL_DIALOG,listOf(currentId,currentName,currentSpec,currentQuantity).all{contains(journalDialog,it)} &&
                        exactText(currentId,label("商品 #${b.id}","Item #${b.id}")) &&
                        exactText(currentName,b.name) &&
                        exactText(currentSpec,label("当前规格：${b.spec}","Current spec: ${b.spec}")) &&
                        exactText(currentQuantity,label("读取时账面库存：3 包","Recorded stock when read: 3 包")))
                    seek("item-journal.list",Locator.JOURNAL_DIALOG){all ->
                        all.count{tag(it)=="item-journal.record.${b.record}" && contains(journalDialog,it)}==1
                    }
                    val journalNow=exactTag("item-journal.dialog",Locator.JOURNAL_DIALOG)
                    val recordNode=exactTag("item-journal.record.${b.record}",Locator.JOURNAL_DIALOG)
                    sameWindow(journalProof,proveWindow(recordNode,Modal.JOURNAL))
                    requireAt(Locator.JOURNAL_DIALOG,contains(journalNow,recordNode))
                    val expectedRecord=listOf(
                        label("流水 #${b.record}","Record #${b.record}"),
                        label("记录类型：入库","Recorded kind: Inbound"),
                        label("记录原因：未记录","Recorded reason: Not recorded"),
                        label("变动前：0","Before: 0"),
                        label("记录变动：3","Recorded change: 3"),
                        label("变动后：3","After: 3")
                    )
                    for(value in expectedRecord) {
                        requireAt(Locator.JOURNAL_DIALOG,nodes().count{
                            contains(recordNode,it)&&exactText(it,value)&&valid(raw(it))
                        }==1)
                    }
                    taggedTap("item-journal.close",Locator.JOURNAL_DIALOG)
                    compose.waitUntil(10_000){nodes().none{tag(it)=="item-journal.dialog"}}
                    liveRoot(); unchanged()
                    mark(Phase.JOURNAL_SCOPE_CLOSE_UNCHANGED)

                    start(Phase.EXACT_HIERARCHY_READ_ONLY,Locator.HIERARCHY)
                    taggedTap("hierarchy-picker.open",Locator.HIERARCHY)
                    taggedTap("hierarchy-picker.choose.${a.category}",Locator.HIERARCHY,"hierarchy-picker.list")
                    waitReady(listOf(a),zero,a.category)
                    requireAt(Locator.HIERARCHY,vm.inventory.value.items.single().id==a.id &&
                        vm.inventory.value.hierarchySelection?.selectedId==a.category)
                    seekCard(a,profile)
                    taggedTap("hierarchy-picker.open",Locator.HIERARCHY)
                    taggedTap("hierarchy-picker.clear",Locator.HIERARCHY,"hierarchy-picker.list")
                    waitReady(rows,zero)
                    unchanged()
                    mark(Phase.EXACT_HIERARCHY_READ_ONLY)

                    start(Phase.USED_UP_ACCESS_UNCHANGED,Locator.USED_UP)
                    val usedLabel=label("已用完 · 1 种","Used up · 1")
                    seek(where=Locator.USED_UP){all ->
                        val hit=all.filter{exactText(it,usedLabel)}
                        if(hit.size!=1) false else all.count{clicks(it)&&contains(it,hit.single())&&
                            fullyReachable(it,scrollNode(all,null).boundsInRoot,false)}==1
                    }
                    val all=nodes()
                    val usedText=one(all,Locator.USED_UP){exactText(it,usedLabel)}
                    val usedButton=one(all,Locator.USED_UP){clicks(it)&&contains(it,usedText)}
                    tap(usedButton,scrollNode(all,null).boundsInRoot,Locator.USED_UP,false)
                    compose.waitUntil(10_000){vm.inventory.value.usedUpExpanded}
                    seek(where=Locator.USED_UP){n -> n.count{tag(it)=="used-up.card.${zero.id}"}==1}
                    val used=exactTag("used-up.card.${zero.id}",Locator.USED_UP)
                    val local=nodes().filter{contains(used,it)}
                    requireAt(Locator.USED_UP,local.count{tag(it)=="physical-count.entry.${zero.id}"}==1 &&
                        local.count{exactDesc(it,label("入库 1 件：QA Used (Zero)","Add 1 pcs: QA Used (Zero)"))}==1 &&
                        local.count{exactDesc(it,label("删除已用完商品：QA Used (Zero)","Delete used-up item: QA Used (Zero)"))}==1 &&
                        local.none{exactDesc(it,minus(zero))||exactDesc(it,plus(zero))})
                    seek(where=Locator.USED_UP){all ->
                        val usedCards=all.filter{tag(it)=="used-up.card.${zero.id}"}
                        val journals=all.filter{tag(it)=="item-journal.open.${zero.id}"}
                        if(usedCards.size!=1||journals.size!=1) false else {
                            val card=usedCards.single(); val j=journals.single()
                            val parent=chain(card).firstOrNull{contains(it,j)}
                            requireAt(Locator.USED_UP,parent!=null&&parent!==card.layoutInfo&&!contains(card,j)&&
                                exactDesc(j,journal(zero))&&clicks(j)&&enabled(j))
                            val owner=checkNotNull(parent)
                            requireAt(Locator.USED_UP,all.count{tag(it)?.startsWith("used-up.card.")==true&&contains(owner,it)}==1&&
                                all.count{tag(it)?.startsWith("item-journal.open.")==true&&contains(owner,it)}==1)
                            fullyReachable(j,scrollNode(all,null).boundsInRoot)&&
                                inside(j.touchBoundsInRoot,physicalRaw(owner))
                        }
                    }
                    // This is the exact zero-row Journal sibling, observed only.
                    val footerNodes=nodes()
                    val addIcon=one(footerNodes,Locator.FOOTER){exactDesc(it,label("入库","Add Stock"))}
                    val addTarget=one(footerNodes,Locator.FOOTER){clicks(it)&&contains(it,addIcon)}
                    requireAt(Locator.FOOTER,vm.inventory.value.ownsVisibleRows && vm.physicalCountDialog.value==CountDialogState.Closed &&
                        footerNodes.any{exactText(it,label("库存","Inventory"))} &&
                        enabled(addTarget)&&fullyReachable(addTarget,rootRect(addTarget)))
                    liveRoot(); unchanged()
                    mark(Phase.USED_UP_ACCESS_UNCHANGED)
                }
            } finally {
                val priorPhase=phase; val priorLocator=locator
                try {
                    start(Phase.DATABASE_SIX_SEQUENCE_UNCHANGED,Locator.SNAPSHOT)
                    unchanged()
                } finally {
                    val beforeRestorePhase=phase; val beforeRestoreLocator=locator
                    locator=Locator.ROOT
                    val restore=automation.serviceInfo
                    restore.flags=oldFlags
                    automation.serviceInfo=restore
                    requireAt(Locator.ROOT,automation.serviceInfo.flags==oldFlags)
                    phase=beforeRestorePhase; locator=beforeRestoreLocator
                }
                phase=priorPhase; locator=priorLocator
            }
            mark(Phase.DATABASE_SIX_SEQUENCE_UNCHANGED)
            mark(Phase.UI_FINISHED_NO_STOCK_DML)
        } catch (_: Throwable) {
            throw AssertionError("PHASE_${phase.name}_LOCATOR_${locator.name}")
        }
    }
}
