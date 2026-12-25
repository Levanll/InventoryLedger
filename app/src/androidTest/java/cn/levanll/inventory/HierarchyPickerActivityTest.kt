package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.database.Cursor
import android.os.Build
import android.view.KeyEvent
import android.view.WindowInsets
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.domain.recovery.RecoverySnapshotDecoderV1
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.*
import kotlinx.coroutines.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** Actual Next Activity user routes only. Each method uses a separate virgin
 * disposable app sandbox. Only the dedicated zero method commits one
 * expressly synthetic stock change; no Save, Count confirm or Delete.
 */
@OptIn(ExperimentalTestApi::class)
class HierarchyPickerActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val at = 1764979200123L
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private data class Seed(
        val rootA: Long, val leafA: Long, val rootB: Long, val leafB: Long,
        val active: List<Long>, val zeroA: Long, val zeroB: Long,
        val direct: Long, val unclassified: Long, val longPath: List<Pair<Long, String>> = emptyList()
    )
    private data class Session(val scenario: ActivityScenario<MainActivity>, val activity: MainActivity,
        val vm: MainViewModel, val db: AppDatabase, val seed: Seed)
    private fun gate(ok: Boolean, stage: String) {
        if (!ok) throw AssertionError("QA_HIERARCHY_UI_" + stage)
    }
    private fun exact(c: Configuration, mode: String) = c.orientation == Configuration.ORIENTATION_PORTRAIT &&
        c.densityDpi == 320 && ((mode == "normal" && c.screenWidthDp == 400 && c.fontScale.toRawBits() == 1f.toRawBits()) ||
        (mode == "compact" && c.screenWidthDp == 320 && c.fontScale.toRawBits() == 2f.toRawBits()))

    private suspend fun seed(db: AppDatabase, kind: String): Seed = db.withTransaction {
        val cats = db.categoryDao()
        val items = db.itemDao()
        if (kind == "long") {
            val names = listOf("R\n".repeat(2048), "M\n".repeat(2048), "L\n".repeat(2048))
            gate(names.all { it.toByteArray(Charsets.UTF_8).size == 4096 && it.isNotBlank() }, "LONG_SEED_EXACT")
            val a = cats.insert(CategoryEntity(name = names[0], sort = 9001, createdAt = at))
            val b = cats.insert(CategoryEntity(name = names[1], parentId = a, depth = 2, createdAt = at))
            val c = cats.insert(CategoryEntity(name = names[2], parentId = b, depth = 3, createdAt = at))
            return@withTransaction Seed(0, 0, 0, 0, emptyList(), 0, 0, 0, 0,
                listOf(a to names[0], b to names[1], c to names[2]))
        }
        val a = cats.insert(CategoryEntity(name = "QA/A", sort = 9001, createdAt = at))
        val leafA = cats.insert(CategoryEntity(name = "QA-Same", parentId = a, depth = 2, createdAt = at))
        val b = cats.insert(CategoryEntity(name = "QA/B", sort = 9002, createdAt = at))
        val leafB = cats.insert(CategoryEntity(name = "QA-Same", parentId = b, depth = 2, createdAt = at))
        suspend fun item(name: String, cat: Long?, qty: Double, updated: Long = at,
            spec: String = "", code: String? = null, deleted: Boolean = false, expired: Boolean = false) =
            items.insert(ItemEntity(name = name, categoryId = cat, quantity = qty, unit = "件",
                spec = spec, barcode = code, createdAt = at, updatedAt = updated,
                expiryEnabled = expired, productionDate = if (expired) 946684800000L else null,
                shelfLifeDays = if (expired) 1 else null, deletedAt = if (deleted) at else null))
        val n = if (kind == "functional") 101 else 2
        val active = (1..n).map { i ->
            item("QA-A-$i", leafA, 1.0, at + i,
                spec = if (kind == "rapid" && i == 2) "QA-%_!" else "",
                code = if (kind == "rapid") (if (i == 1) "00123" else "0123") else null)
        }.reversed()
        val zeroA = item("QA-Zero-A", leafA, 0.0)
        val zeroB = item("QA-Zero-B", leafB, 0.0)
        val direct = item("QA-Direct", a, 2.0, expired = kind == "expired")
        val unclassified = item("QA-Unclassified", null, 3.0)
        item("QA-Deleted", leafA, 9.0, deleted = true)
        Seed(a, leafA, b, leafB, active, zeroA, zeroB, direct, unclassified)
    }

    private fun withSession(mode: String, kind: String, block: (Session) -> Unit) {
        val c = inst.targetContext
        val file = c.getDatabasePath("inventory.db")
        gate(InstrumentationRegistry.getArguments().getString("responsiveGeometryMode") == mode &&
            InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" && Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            c.packageName == "cn.levanll.inventory.next" &&
            (c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 && exact(c.resources.configuration, mode) &&
            listOf(file, File(file.path + "-wal"), File(file.path + "-shm"), File(file.path + "-journal")).none { it.exists() },
            "IDENTITY_VIRGIN_PROFILE")
        val db = AppDatabase.get(c)
        val seed = runBlocking(Dispatchers.IO) { seed(db, kind) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var s: Session
            scenario.onActivity { a ->
                gate(exact(a.resources.configuration, mode), "ACTUAL_ACTIVITY_PROFILE")
                s = Session(scenario, a, ViewModelProvider(a)[MainViewModel::class.java], db, seed)
            }
            compose.waitUntil(30_000) {
                val v = s.vm.inventory.value
                v.ownsVisibleRows && !v.loading && !v.filterLoadFailed && v.hierarchySelection == null &&
                    v.selectedCat == null && v.keyword.isEmpty() && v.expiredDialogShown &&
                    v.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                    (if (kind == "expired") v.expiredOnLaunch.map { it.id } == listOf(seed.direct)
                        else v.expiredOnLaunch.isEmpty()) && s.vm.settings.value.consentLoaded && !s.vm.settings.value.updateChannelAvailable
            }
            awaitVmIdle(s)
            gate(I18n.lang == Lang.ZH, "VIRGIN_LANGUAGE")
            if (kind == "long") {
                gate(s.vm.inventory.value.items.isEmpty() && s.vm.inventory.value.usedUp.isEmpty() &&
                    s.vm.inventory.value.inStockKinds == 0, "LONG_EMPTY_START")
            } else {
                global(s, expectedExpiring = if (kind == "expired") 1 else 0)
                gate(s.vm.inventory.value.usedUp.map { it.id }.toSet() == setOf(seed.zeroA, seed.zeroB), "STARTUP_USED_UP")
            }
            block(s)
        }
    }

    private fun awaitVmIdle(s: Session) {
        compose.waitUntil(30_000) {
            s.vm.viewModelScope.coroutineContext[Job]?.children?.none { !it.isCompleted } == true
        }
    }

    private fun sameActivity(s: Session) {
        s.scenario.onActivity { a ->
            gate(a === s.activity && ViewModelProvider(a)[MainViewModel::class.java] === s.vm, "SAME_ACTIVITY_VM")
        }
    }
    private fun witness(s: Session): ByteArray = runBlocking(Dispatchers.IO) {
        RecoveryCapture(s.db).capture("QA-HIERARCHY-UI", at)
    }
    private fun unchanged(s: Session, before: ByteArray, stage: String) =
        gate(witness(s).contentEquals(before), stage)
    private fun onlyRename(before: ByteArray, after: ByteArray, id: Long, name: String) {
        val a = RecoverySnapshotDecoderV1.decode(before)
        val b = RecoverySnapshotDecoderV1.decode(after)
        gate(a.categories.single { it.id == id }.name != name &&
            b == a.copy(categories = a.categories.map { if (it.id == id) it.copy(name = name) else it }),
            "EXACT_FIXTURE_RENAME")
    }

    private fun global(s: Session, removed: Boolean = false, expectedExpiring: Int = 0) {
        val n = s.seed.active.size - if (removed) 1 else 0
        val v = s.vm.inventory.value
        gate(v.inStockKinds == n + 2 && v.totalQty == n + 5.0 &&
            v.cats.associate { it.id to it.count } == mapOf(s.seed.rootA to n + 1) &&
            v.lowCount == 0 && v.expiringCount == expectedExpiring, "GLOBAL_COUNTS")
    }

    private fun visibleBounds(node: SemanticsNodeInteraction, label: String, minDp: Float = 0f): Rect {
        node.assertIsDisplayed()
        val clipped = node.getBoundsInRoot()
        val whole = node.getUnclippedBoundsInRoot()
        val bounds = node.fetchSemanticsNode().boundsInRoot
        val cw = clipped.right.value - clipped.left.value
        val ch = clipped.bottom.value - clipped.top.value
        val ww = whole.right.value - whole.left.value
        val wh = whole.bottom.value - whole.top.value
        gate(listOf(cw, ch, ww, wh, bounds.left, bounds.top, bounds.right, bounds.bottom).all { it.isFinite() } &&
            cw > 0 && ch > 0 && ww > 0 && wh > 0 && bounds.width > 0 && bounds.height > 0, "POSITIVE_GEOMETRY_" + label)
        gate(abs(cw - ww) <= 1f && abs(ch - wh) <= 1f &&
            abs(clipped.left.value - whole.left.value) <= 1f && abs(clipped.top.value - whole.top.value) <= 1f &&
            abs(clipped.right.value - whole.right.value) <= 1f && abs(clipped.bottom.value - whole.bottom.value) <= 1f,
            "UNCLIPPED_GEOMETRY_" + label)
        gate(cw >= minDp && ch >= minDp, "MIN_TARGET_" + label)
        return bounds
    }
    private fun touch(node: SemanticsNodeInteraction, label: String, minDp: Float = 0f) {
        visibleBounds(node.assertIsEnabled().assertHasClickAction(), label, minDp)
        node.performTouchInput { click(center) }
    }
    private fun fullText(node: SemanticsNodeInteraction, expected: String, label: String) {
        node.assertTextEquals(expected)
        visibleBounds(node, label)
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            gate(action(layouts), "TEXT_LAYOUT_AVAILABLE_" + label)
        }
        gate(layouts.size == 1, "TEXT_LAYOUT_UNIQUE_" + label)
        val layout = layouts.single()
        gate(layout.layoutInput.text.text == expected && !layout.didOverflowWidth && !layout.didOverflowHeight &&
            !layout.hasVisualOverflow && layout.lineCount > 0 &&
            (0 until layout.lineCount).none { layout.isLineEllipsized(it) }, "FULL_TEXT_" + label)
    }
    private fun one(m: SemanticsMatcher, unmerged: Boolean = false): SemanticsNodeInteraction {
        compose.onAllNodes(m, useUnmergedTree = unmerged).assertCountEquals(1)
        return compose.onNode(m, useUnmergedTree = unmerged)
    }
    private fun button(tag: String, label: String, text: String? = null) {
        val m = hasTestTag(tag)
        val n = one(m)
        val bounds = visibleBounds(n.assertHasClickAction().assertIsEnabled(), label, 48f)
        if (text != null) {
            val child = one(hasAnyAncestor(m) and hasText(text) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), true)
            val tb = visibleBounds(child, label + "_LABEL")
            gate(tb.left >= bounds.left && tb.right <= bounds.right && tb.top >= bounds.top && tb.bottom <= bounds.bottom,
                "LABEL_CONTAINED_" + label)
            fullText(child, text, label + "_LABEL")
        }
        touch(n, label, 48f)
    }
    private val vertical = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
    private fun pickerTarget(tag: String) {
        val l = one(hasTestTag("hierarchy-picker.list"))
        l.performScrollToNode(hasTestTag(tag))
        one(hasTestTag(tag)).performScrollTo()
    }
    private fun inventoryTarget(m: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag("hierarchy-picker.dialog").assertDoesNotExist()
        one(vertical).performScrollToNode(m)
        val n = one(m)
        n.performScrollTo()
        return n
    }
    private fun pickerOpen(zh: Boolean, selected: Boolean = false) {
        val label = if (selected) { if (zh) "分类筛选 · 已选" else "Category filter · selected" }
            else { if (zh) "分类筛选" else "Category filter" }
        button("hierarchy-picker.open", "PICKER_OPEN", label)
        compose.onNodeWithTag("hierarchy-picker.dialog").assertIsDisplayed()
        if (selected) one(hasTestTag("hierarchy-picker.list")).performScrollToIndex(1)
        val actualRow = SemanticsMatcher("actual hierarchy graph row") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("hierarchy-picker.row.") == true
        }
        // Positive graph-row evidence on the actual composed list, not absence
        // of a possibly offscreen Loading node.
        compose.waitUntil(30_000) { compose.onAllNodes(actualRow, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        one(hasTestTag("hierarchy-picker.title")).assertTextEquals(if (zh) "分类筛选" else "Category filter")
    }
    private fun chooseOrdinary(id: Long, zh: Boolean, expectedSegments: List<String>? = null) {
        if (expectedSegments != null) for ((i, name) in expectedSegments.withIndex()) {
            val tag = "hierarchy-picker.row.$id.segment.${i + 1}"
            pickerTarget(tag)
            fullText(one(hasTestTag(tag), true), name, "PATH_SEGMENT")
        }
        val tag = "hierarchy-picker.choose.$id"
        pickerTarget(tag)
        button(tag, "PICKER_CHOOSE", if (zh) "筛选分类 #$id" else "Filter category #$id")
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("hierarchy-picker.dialog").fetchSemanticsNodes().isEmpty() }
    }
    private fun ready(s: Session, selected: Long?, ids: List<Long>, zeros: List<Long>,
        keyword: String = "", limit: Int = 100, more: Boolean = false) {
        compose.waitUntil(30_000) {
            val v = s.vm.inventory.value
            v.ownsVisibleRows && !v.loading && !v.filterLoadFailed && v.hierarchyFailure == null &&
                v.selectedCat == null && v.hierarchySelection?.selectedId == selected && v.keyword == keyword &&
                v.requestedWindowLimit == limit && v.hasMoreInStockMatches == more &&
                v.items.map { it.id } == ids && v.usedUp.map { it.id }.toSet() == zeros.toSet() && v.usedUp.size == zeros.size
        }
    }
    private fun closePicker(zh: Boolean) {
        button("hierarchy-picker.close", "PICKER_CLOSE", if (zh) "关闭" else "Close")
        compose.onNodeWithTag("hierarchy-picker.dialog").assertDoesNotExist()
    }
    private fun legacyReady(s: Session) {
        val x = s.seed
        ready(s, null, (x.active + x.direct + x.unclassified).take(100), listOf(x.zeroA, x.zeroB),
            more = x.active.size + 2 > 100)
    }
    private fun chip(label: String): SemanticsMatcher = hasText(label) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    @Test fun normalBilingualHierarchyPickerScopeAndLegacyControls() = functional("normal")
    @Test fun compactBilingualHierarchyPickerScopeAndLegacyControls() = functional("compact")

    private fun functional(mode: String) = withSession(mode, "functional") { s ->
        val x = s.seed
        val before = witness(s)
        for (zh in listOf(true, false)) {
            gate((I18n.lang == Lang.ZH) == zh, "FUNCTIONAL_LANGUAGE")
            legacyReady(s)
            compose.onAllNodes(chip(if (zh) "全部" else "All")).assertCountEquals(0)
            pickerOpen(zh)
            chooseOrdinary(x.leafA, zh, listOf("QA/A", "QA-Same"))
            ready(s, x.leafA, x.active.take(100), listOf(x.zeroA), more = true)
            gate(s.vm.inventory.value.hierarchySelection?.rawPath?.map { it.id } == listOf(x.rootA, x.leafA), "FUNCTIONAL_PATH_ID")
            one(chip(if (zh) "全部" else "All")).assertIsNotSelected()
            one(chip("QA/A")).assertIsNotSelected()
            global(s)
            val more = hasText(if (zh) "显示更多" else "Show more") and hasClickAction()
            touch(inventoryTarget(more), "SHOW_MORE", 48f)
            ready(s, x.leafA, x.active, listOf(x.zeroA), limit = 200)
            global(s)
            pickerOpen(zh, selected = true)
            chooseOrdinary(x.leafB, zh, listOf("QA/B", "QA-Same"))
            ready(s, x.leafB, emptyList(), listOf(x.zeroB))
            gate(s.vm.inventory.value.hierarchySelection?.rawPath?.map { it.id } == listOf(x.rootB, x.leafB), "ZERO_ONLY_PATH")
            val used = hasText(if (zh) "已用完 · 1 种" else "Used up · 1") and hasClickAction()
            if (!s.vm.inventory.value.usedUpExpanded) touch(inventoryTarget(used), "USED_UP_EXPAND")
            compose.waitUntil(10_000) { s.vm.inventory.value.usedUpExpanded }
            visibleBounds(inventoryTarget(hasTestTag("physical-count.entry.${x.zeroB}")), "OLD_USED_COUNT", 48f)
            visibleBounds(inventoryTarget(hasTestTag("item-journal.open.${x.zeroB}")), "OLD_USED_HISTORY", 48f)
            pickerOpen(zh, selected = true)
            pickerTarget("hierarchy-picker.clear")
            button("hierarchy-picker.clear", "PICKER_CLEAR", if (zh) "清除分类筛选" else "Clear category filter")
            legacyReady(s)
            global(s)
            val beforeCancel = s.vm.inventory.value
            pickerOpen(zh)
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("hierarchy-picker.dialog").fetchSemanticsNodes().isEmpty() }
            gate(s.vm.inventory.value === beforeCancel, "BACK_NO_SELECTION")
            pickerOpen(zh)
            closePicker(zh)
            gate(s.vm.inventory.value === beforeCancel, "CLOSE_NO_SELECTION")
            visibleBounds(one(hasTestTag("restock.open")), "OLD_RESTOCK", 48f)
            visibleBounds(one(hasTestTag("expiry.review.open")), "OLD_EXPIRY", 48f)
            visibleBounds(one(hasContentDescription(if (zh) "入库" else "Add Stock")), "OLD_ADD", 48f)
            sameActivity(s)
            if (zh) {
                touch(one(hasText("EN") and hasClickAction()), "LANGUAGE_SWITCH")
                compose.waitUntil(10_000) { I18n.lang == Lang.EN }
            }
        }
        unchanged(s, before, "FUNCTIONAL_READ_ONLY")
    }

    @Test fun compactAdversarialMultilinePathDetailsAndPersistentEscape() = withSession("compact", "long") { s ->
        val before = witness(s)
        val path = s.seed.longPath
        val id = path.last().first
        pickerOpen(true)
        val viewTag = "hierarchy-picker.details.open.$id"
        pickerTarget(viewTag)
        button(viewTag, "LONG_VIEW", "查看完整路径 #$id")
        one(hasTestTag("hierarchy-picker.details.identity")).assertTextEquals("分类 #$id")
        sampleLongChunks(path)
        val list = one(hasTestTag("hierarchy-picker.list"))
        list.performScrollToIndex(385)
        button("hierarchy-picker.details.choose.$id", "LONG_CHOOSE", "筛选分类 #$id")
        ready(s, id, emptyList(), emptyList())
        gate(s.vm.inventory.value.hierarchySelection?.rawPath?.map { it.id to it.name } == path, "LONG_EXACT_VM_PATH")
        compose.onNodeWithText("没有可显示的商品。可调整搜索或分类。").assertIsDisplayed()
        pickerOpen(true, selected = true)
        pickerTarget("hierarchy-picker.selected.details")
        button("hierarchy-picker.selected.details", "LONG_HISTORICAL_VIEW", "查看完整路径")
        one(hasTestTag("hierarchy-picker.details.identity")).assertTextEquals("此前选择的路径 #$id")
        sampleLongChunks(path)
        button("hierarchy-picker.details.back", "LONG_BACK_TO_LIST", "返回分类列表")
        one(hasTestTag("hierarchy-picker.title")).assertTextEquals("分类筛选")
        pickerTarget("hierarchy-picker.selected.details")
        button("hierarchy-picker.selected.details", "LONG_HISTORICAL_REOPEN", "查看完整路径")
        closePicker(true)
        gate(s.vm.inventory.value.hierarchySelection?.rawPath?.map { it.id to it.name } == path, "LONG_CLOSE_NO_CHANGE")
        sameActivity(s)
        unchanged(s, before, "LONG_READ_ONLY")
    }

    private fun sampleLongChunks(path: List<Pair<Long, String>>) {
        val list = one(hasTestTag("hierarchy-picker.list"))
        for ((i, segment) in path.withIndex()) for (part in listOf(1, 64, 128)) {
            list.performScrollToIndex(i * 128 + part)
            val tag = "hierarchy-picker.details.chunk.${i + 1}.${segment.first}.DISPLAY.$part"
            val n = one(hasTestTag(tag), true).assertIsDisplayed()
            val expected = segment.second.substring((part - 1) * 32, part * 32)
            gate(n.fetchSemanticsNode().config[SemanticsProperties.Text].single().text == expected, "LONG_RAW_CHUNK_SAMPLE")
            val bounds = n.fetchSemanticsNode().boundsInRoot
            gate(bounds.width.isFinite() && bounds.height.isFinite() && bounds.width > 0 && bounds.height > 0,
                "LONG_CHUNK_POSITIVE")
        }
        // Not all long text simultaneously visible: genuine controls remain reachable.
        visibleBounds(one(hasTestTag("hierarchy-picker.close")), "LONG_PERSISTENT_CLOSE", 48f)
        visibleBounds(one(hasTestTag("hierarchy-picker.details.back")), "LONG_PERSISTENT_BACK", 48f)
    }

    private fun searchField(): SemanticsNodeInteraction = one(hasSetTextAction())
    private fun imeVisible(s: Session): Boolean {
        var visible = false
        s.scenario.onActivity { a ->
            gate(a === s.activity && a.hasWindowFocus(), "IME_SAME_ACTIVITY")
            val insets = requireNotNull(a.window.decorView.rootWindowInsets)
            visible = insets.isVisible(WindowInsets.Type.ime())
        }
        return visible
    }
    private fun settleIme(s: Session) {
        if (imeVisible(s)) {
            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(10_000) { !imeVisible(s) }
        }
        // User-equivalent hardware keyboard input is valid whether a soft
        // keyboard is naturally visible or not. Do not claim soft IME proof.
        gate(!imeVisible(s), "IME_SETTLED")
        sameActivity(s)
    }
    @Test fun actualRapidExplicitSearchRetainsExactInputAndWrapper() = withSession("normal", "rapid") { s ->
        val x = s.seed
        val before = witness(s)
        pickerOpen(true)
        chooseOrdinary(x.leafA, true)
        ready(s, x.leafA, x.active, listOf(x.zeroA))
        val selection = s.vm.inventory.value.hierarchySelection
        touch(searchField(), "SEARCH_FOCUS", 48f)
        searchField().assertIsFocused()
        inst.sendStringSync("00123")
        ready(s, x.leafA, listOf(x.active.last()), emptyList(), keyword = "00123")
        gate(searchField().fetchSemanticsNode().config[SemanticsProperties.EditableText].text == "00123" &&
            s.vm.inventory.value.hierarchySelection === selection, "RAPID_BARCODE_INPUT")
        settleIme(s)
        touch(one(hasContentDescription("清空")), "SEARCH_CLEAR", 48f)
        ready(s, x.leafA, x.active, listOf(x.zeroA))
        touch(searchField(), "SEARCH_REFOCUS", 48f)
        searchField().assertIsFocused()
        inst.sendStringSync("%_!")
        ready(s, x.leafA, listOf(x.active.first()), emptyList(), keyword = "%_!")
        gate(searchField().fetchSemanticsNode().config[SemanticsProperties.EditableText].text == "%_!" &&
            s.vm.inventory.value.hierarchySelection === selection, "RAPID_LITERAL_INPUT")
        settleIme(s)
        touch(one(hasContentDescription("清空")), "SEARCH_CLEAR_FINAL", 48f)
        ready(s, x.leafA, x.active, listOf(x.zeroA))
        unchanged(s, before, "RAPID_READ_ONLY")
    }

    private fun withHeldWriter(s: Session, verifyInside: suspend () -> Unit = {}, block: (() -> Unit) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = scope.async {
            s.db.withTransaction {
                verifyInside()
                gate(entered.complete(Unit), "HELD_ENTERED_ONCE")
                withTimeout(30_000) { release.await() }
            }
        }
        val assertHeld = {
            gate(entered.isCompleted && holder.isActive && !holder.isCompleted && !release.isCompleted,
                "HELD_STILL_ACTIVE_UNRELEASED")
        }
        try {
            runBlocking { withTimeout(30_000) { entered.await() } }
            assertHeld()
            block(assertHeld)
            assertHeld()
            gate(release.complete(Unit), "HELD_RELEASE_ONCE")
            // Unlike join(), await() propagates a failed or cancelled transaction.
            runBlocking { withTimeout(30_000) { holder.await() } }
            gate(holder.isCompleted && !holder.isCancelled, "HELD_RELEASED_SUCCESS")
        } finally {
            // Also runs when fixture assertions, enter wait, or successful await fail.
            scope.cancel()
            runBlocking { withTimeout(30_000) { holder.join() } }
        }
    }
    @Test fun actualActivityLifecycleHeldPickerAndTabReturn() = withSession("normal", "general") { s ->
        val x = s.seed
        val before = witness(s)
        val snapshot = s.vm.inventory.value
        withHeldWriter(s) { assertHeld ->
            button("hierarchy-picker.open", "HELD_OPEN", "分类筛选")
            compose.onNodeWithTag("hierarchy-picker.loading").assertIsDisplayed()
            assertHeld()
            gate(s.vm.inventory.value === snapshot, "HELD_SAME_VM_SNAPSHOT")
            assertHeld()
            s.scenario.moveToState(Lifecycle.State.STARTED)
            assertHeld()
        }
        s.scenario.moveToState(Lifecycle.State.RESUMED)
        sameActivity(s)
        compose.onNodeWithTag("hierarchy-picker.dialog").assertDoesNotExist()
        gate(s.vm.inventory.value === snapshot, "PAUSE_NO_APPLY")
        pickerOpen(true)
        closePicker(true)
        val stats = hasText("统计") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        touch(one(stats), "STATS_TAB")
        one(stats).assertIsSelected()
        val inv = hasText("库存") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        touch(one(inv), "INVENTORY_TAB")
        one(inv).assertIsSelected()
        sameActivity(s)
        pickerOpen(true)
        chooseOrdinary(x.leafA, true)
        ready(s, x.leafA, x.active, listOf(x.zeroA))
        // Actual global Add remains available in explicit scope, no Save.
        touch(one(hasContentDescription("入库")), "ADD_INBOUND", 48f)
        compose.waitUntil(30_000) { !s.vm.inbound.value.initializing }
        touch(one(hasContentDescription("返回")), "INBOUND_TOOLBAR_BACK", 48f)
        compose.waitUntil(30_000) { s.vm.inbound.value == InboundUiState() }
        sameActivity(s)
        pickerOpen(true, selected = true)
        closePicker(true)
        ready(s, x.leafA, x.active, listOf(x.zeroA))
        unchanged(s, before, "LIFECYCLE_READ_ONLY")
    }

    @Test fun actualStalePathVisibleRefusalPassiveLatchAndDeliberateRecovery() = withSession("normal", "general") { s ->
        val x = s.seed
        val initial = witness(s)
        val snapshot = s.vm.inventory.value
        pickerOpen(true)
        val old = "hierarchy-picker.choose.${x.leafA}"
        pickerTarget(old)
        runBlocking(Dispatchers.IO) { s.db.categoryDao().rename(x.leafA, "QA-Renamed") }
        val renamed = witness(s)
        onlyRename(initial, renamed, x.leafA, "QA-Renamed")
        gate(s.vm.inventory.value === snapshot, "STALE_GRAPH_UNCHANGED_VM")
        button(old, "STALE_PICK", "筛选分类 #${x.leafA}")
        refused(s)
        unchanged(s, renamed, "STALE_READ_ONLY")
        runBlocking(Dispatchers.IO) { s.db.categoryDao().rename(x.leafA, "QA-Same") }
        val restored = witness(s)
        onlyRename(renamed, restored, x.leafA, "QA-Same")
        // Fixture background refresh, not a user-entry claim.
        s.scenario.onActivity { s.vm.refreshInventory() }
        awaitVmIdle(s)
        refused(s)
        unchanged(s, restored, "PASSIVE_REFUSAL_READ_ONLY")
        pickerOpen(true, selected = true)
        chooseOrdinary(x.leafA, true, listOf("QA/A", "QA-Same"))
        ready(s, x.leafA, x.active, listOf(x.zeroA))
        unchanged(s, restored, "FRESH_RESELECT_READ_ONLY")
        // One more exact fixture rename to exercise actual main error Clear.
        pickerOpen(true, selected = true)
        // Re-selecting same current path is intentionally a no-op while ready;
        // choose a different graph branch by first clearing through the picker,
        // then capture a path before the controlled rename.
        pickerTarget("hierarchy-picker.clear")
        button("hierarchy-picker.clear", "PRE_CLEAR", "清除分类筛选")
        legacyReady(s)
        pickerOpen(true)
        pickerTarget(old)
        runBlocking(Dispatchers.IO) { s.db.categoryDao().rename(x.leafA, "QA-Renamed-Again") }
        val second = witness(s)
        onlyRename(restored, second, x.leafA, "QA-Renamed-Again")
        button(old, "STALE_PICK_AGAIN", "筛选分类 #${x.leafA}")
        refused(s)
        button("hierarchy-picker.inventory-clear", "MAIN_ERROR_CLEAR", "清除分类筛选")
        legacyReady(s)
        unchanged(s, second, "ERROR_CLEAR_READ_ONLY")
        gate(!initial.contentEquals(second), "RENAME_CONTROL_CHANGED_ONLY")
    }
    private fun refused(s: Session) {
        compose.waitUntil(30_000) {
            val v = s.vm.inventory.value
            v.hierarchySelection?.selectedId == s.seed.leafA && v.hierarchyFailure == HierarchyFilterFailure.SELECTION_UNAVAILABLE &&
                v.filterLoadFailed && !v.loading && !v.ownsVisibleRows && !v.hasMoreInStockMatches && v.visibleRowsScope == null
        }
        compose.onNodeWithTag("hierarchy-picker.inventory-error").assertIsDisplayed()
        fullText(one(hasTestTag("hierarchy-picker.inventory-error"), true),
            "此前选择的分类已变化或不可用。请重新选择或清除分类筛选。", "TYPED_REFUSAL")
        compose.onNodeWithTag("hierarchy-picker.inventory-retry").assertDoesNotExist()
        compose.onNodeWithTag("physical-count.entry.${s.seed.active.first()}").assertDoesNotExist()
        gate(s.vm.inventory.value.hierarchySelection?.rawPath?.last()?.name == "QA-Same", "HISTORICAL_RAW_PATH")
    }

    @Test fun actualStartupExpiryPriorityBlocksPickerUntilAcknowledged() = withSession("normal", "expired") { s ->
        val before = witness(s)
        gate(s.vm.inventory.value.expiredOnLaunch.map { it.id } == listOf(s.seed.direct), "STARTUP_EXPIRED_EXACT")
        compose.onNodeWithText("有 1 件商品已过期").assertIsDisplayed()
        one(hasTestTag("hierarchy-picker.open")).assertIsNotEnabled()
        compose.onNodeWithTag("hierarchy-picker.dialog").assertDoesNotExist()
        touch(one(hasText("知道了") and hasClickAction()), "EXPIRED_ACKNOWLEDGE")
        compose.waitUntil(10_000) { s.vm.inventory.value.expiredOnLaunch.isEmpty() }
        one(hasTestTag("hierarchy-picker.open")).assertIsEnabled()
        pickerOpen(true)
        closePicker(true)
        gate(s.vm.inventory.value.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
            s.vm.inventory.value.expiredDialogShown && s.vm.inventory.value.expiredOnLaunch.isEmpty(),
            "EXPIRED_ACK_RETAINED")
        unchanged(s, before, "EXPIRED_PRIORITY_READ_ONLY")
    }

    @Test fun actualModalPriorityAndAuthorizedOneSyntheticZeroKeep() = withSession("normal", "general") { s ->
        val x = s.seed
        val before = witness(s)
        pickerOpen(true)
        chooseOrdinary(x.leafA, true)
        ready(s, x.leafA, x.active, listOf(x.zeroA))
        // Genuine existing read-only modal entries and close; no confirm.
        val target = x.active.last()
        touch(inventoryTarget(hasTestTag("physical-count.entry.$target")), "COUNT_PREVIEW", 48f)
        compose.waitUntil(30_000) { s.vm.physicalCountDialog.value is CountDialogState.Ready }
        compose.onNodeWithTag("physical-count.dialog").assertIsDisplayed()
        compose.onNodeWithTag("hierarchy-picker.dialog").assertDoesNotExist()
        touch(one(hasTestTag("physical-count.close")), "COUNT_CLOSE")
        touch(inventoryTarget(hasTestTag("item-journal.open.$target")), "HISTORY_OPEN", 48f)
        compose.onNodeWithTag("item-journal.dialog").assertIsDisplayed()
        compose.onNodeWithTag("hierarchy-picker.dialog").assertDoesNotExist()
        touch(one(hasTestTag("item-journal.close")), "HISTORY_CLOSE", 48f)
        touch(one(hasTestTag("restock.open")), "RESTOCK_OPEN", 48f)
        compose.onNodeWithTag("restock.dialog").assertIsDisplayed()
        compose.onNodeWithTag("hierarchy-picker.dialog").assertDoesNotExist()
        touch(one(hasTestTag("restock.close")), "RESTOCK_CLOSE", 48f)
        touch(one(hasTestTag("expiry.review.open")), "EXPIRY_OPEN", 48f)
        compose.onNodeWithTag("expiry.review.dialog").assertIsDisplayed()
        compose.onNodeWithTag("hierarchy-picker.dialog").assertDoesNotExist()
        touch(one(hasTestTag("expiry.review.close")), "EXPIRY_CLOSE", 48f)
        unchanged(s, before, "PRE_ZERO_READ_ONLY")
        val prior = RecoverySnapshotDecoderV1.decode(before)
        gate(prior.records.isEmpty() && prior.sequences.stockRecord == 0L && stockSequence(s) == null, "STOCK_SEQ_ABSENT")
        val minus = hasContentDescription("减少库存：QA-A-1")
        val n = inventoryTarget(minus)
        withHeldWriter(s, verifyInside = {
            val known = requireNotNull(s.db.itemDao().getById(target))
            gate(known.quantity == 1.0 && known.deletedAt == null, "HELD_KNOWN_PREWRITE")
            s.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM stock_record").use { c ->
                gate(c.moveToFirst() && c.getType(0) == Cursor.FIELD_TYPE_INTEGER &&
                    c.getLong(0) == 0L && !c.moveToNext(), "HELD_NO_RECORDS")
            }
            s.db.openHelper.readableDatabase.query("SELECT seq FROM sqlite_sequence WHERE name='stock_record'").use { c ->
                gate(!c.moveToFirst(), "HELD_STOCK_SEQ_ABSENT")
            }
        }) { assertHeld ->
            touch(n, "ONE_SYNTHETIC_MINUS")
            button("hierarchy-picker.open", "PICKER_DURING_AUTHORIZED_ZERO", "分类筛选 · 已选")
            compose.onNodeWithTag("hierarchy-picker.loading").assertIsDisplayed()
            assertHeld()
            compose.onNodeWithText("删除「QA-A-1」？").assertDoesNotExist()
            assertHeld()
        }
        compose.waitUntil(30_000) { compose.onAllNodesWithText("删除「QA-A-1」？").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("hierarchy-picker.dialog").assertDoesNotExist()
        touch(one(hasText("保留记录") and hasClickAction()), "ZERO_KEEP_ONLY")
        ready(s, x.leafA, x.active.filter { it != target }, listOf(x.zeroA, target))
        global(s, removed = true)
        val after = RecoverySnapshotDecoderV1.decode(witness(s))
        val record = after.records.single()
        val oldItem = prior.items.single { it.id == target }
        val newItem = after.items.single { it.id == target }
        gate(record.id == 1L && record.itemId == target && record.type == "OUT" && record.reason == "MANUAL" &&
            record.note == "Quick remove" && record.delta == -1.0 && record.beforeQty == 1.0 && record.afterQty == 0.0 &&
            record.batchId == null && record.revertedBy == null && newItem.updatedAt == record.createdAt &&
            oldItem.quantity == 1.0 && newItem.quantity == 0.0 && newItem.deletedAt == null, "EXACT_SYNTHETIC_OUT")
        gate(after.sequences == prior.sequences.copy(stockRecord = 1L) && stockSequence(s) == 1L &&
            after.copy(sequences = prior.sequences, records = prior.records,
                items = after.items.map { if (it.id == target) it.copy(quantity = oldItem.quantity, updatedAt = oldItem.updatedAt) else it }) == prior,
            "EXACT_SINGLE_DELTA_ALL_OTHER_ROWS")
        sameActivity(s)
    }

    private fun stockSequence(s: Session): Long? = runBlocking(Dispatchers.IO) {
        s.db.withTransaction {
            s.db.openHelper.readableDatabase.query("SELECT seq FROM sqlite_sequence WHERE name='stock_record'").use { c ->
                if (!c.moveToFirst()) null else {
                    gate(c.getType(0) == Cursor.FIELD_TYPE_INTEGER, "STOCK_SEQ_INTEGER")
                    val seq = c.getLong(0)
                    gate(!c.moveToNext(), "STOCK_SEQ_UNIQUE")
                    seq
                }
            }
        }
    }
}
