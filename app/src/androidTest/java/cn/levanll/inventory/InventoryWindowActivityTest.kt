package cn.levanll.inventory

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowInsets
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cn.levanll.inventory.data.db.AppDatabase
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.InventoryUiState
import cn.levanll.inventory.ui.LaunchExpiryDecision
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** Actual Next Inventory bounded active window in a virgin private synthetic database; never a stock action. */
@OptIn(ExperimentalTestApi::class)
class InventoryWindowActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    fun visibleBounds(node: SemanticsNodeInteraction, label: String, minDp: Float = 0f): Rect {
        node.assertIsDisplayed()
        val clipped = node.getBoundsInRoot()
        val whole = node.getUnclippedBoundsInRoot()
        val bounds = node.fetchSemanticsNode().boundsInRoot
        val cw = clipped.right.value - clipped.left.value
        val ch = clipped.bottom.value - clipped.top.value
        val ww = whole.right.value - whole.left.value
        val wh = whole.bottom.value - whole.top.value
        assertTrue("$label invalid dp bounds",
            listOf(clipped.left.value, clipped.top.value, clipped.right.value, clipped.bottom.value,
                whole.left.value, whole.top.value, whole.right.value, whole.bottom.value,
                cw, ch, ww, wh, bounds.left, bounds.top, bounds.right, bounds.bottom).all { it.isFinite() } &&
                cw > 0f && ch > 0f && ww > 0f && wh > 0f && bounds.width > 0f && bounds.height > 0f)
        assertTrue("$label clipped width", abs(cw - ww) <= 1f)
        assertTrue("$label clipped height", abs(ch - wh) <= 1f)
        assertTrue("$label clipped left", abs(clipped.left.value - whole.left.value) <= 1f)
        assertTrue("$label clipped top", abs(clipped.top.value - whole.top.value) <= 1f)
        assertTrue("$label clipped right", abs(clipped.right.value - whole.right.value) <= 1f)
        assertTrue("$label clipped bottom", abs(clipped.bottom.value - whole.bottom.value) <= 1f)
        assertTrue("$label undersized", cw >= minDp && ch >= minDp)
        return bounds
    }

    fun fullText(node: SemanticsNodeInteraction, label: String, expected: String) {
        node.assertTextEquals(expected)
        visibleBounds(node, label)
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            assertTrue("$label text layout unavailable", action(layouts))
        }
        assertEquals("$label one actual layout", 1, layouts.size)
        val layout = layouts.single()
        assertEquals("$label actual laid-out text", expected, layout.layoutInput.text.text)
        assertFalse("$label horizontal text overflow", layout.didOverflowWidth)
        assertFalse("$label vertical text overflow", layout.didOverflowHeight)
        assertFalse("$label visual overflow", layout.hasVisualOverflow)
        assertTrue("$label no line layout", layout.lineCount > 0)
        assertFalse("$label ellipsized", (0 until layout.lineCount).any { layout.isLineEllipsized(it) })
    }

    fun touch(node: SemanticsNodeInteraction, label: String, minDp: Float = 0f) {
        visibleBounds(node.assertHasClickAction().assertIsEnabled(), label, minDp)
        node.performTouchInput { click(center) }
    }



    private data class Seed(val a: Long, val b: Long, val firstLeaf: Long, val secondLeaf: Long,
                            val ids: List<Long>, val used: Long, val deleted: Long, val other: Long)

    @Test fun normalBilingualProgressiveWindowAndReadOnlyState() = exerciseProfile("normal")
    @Test fun compactBilingualProgressiveWindowAndReadOnlyState() = exerciseProfile("compact")

    private fun exerciseProfile(mode: String) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(InstrumentationRegistry.getArguments().getString("responsiveGeometryMode") == mode)
        fun exactConfig(c: Configuration) = c.orientation == Configuration.ORIENTATION_PORTRAIT &&
            c.densityDpi == 320 && ((mode == "normal" && c.screenWidthDp == 400 && c.fontScale.toRawBits() == 1f.toRawBits()) ||
                (mode == "compact" && c.screenWidthDp == 320 && c.fontScale.toRawBits() == 2f.toRawBits()))
        val path = context.getDatabasePath("inventory.db")
        check(InstrumentationRegistry.getArguments().getString("disposableEmulator") == "true" &&
            Build.VERSION.SDK_INT == 34 && Build.HARDWARE == "ranchu" && Build.MODEL == "sdk_gphone64_x86_64" &&
            Build.FINGERPRINT == "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.050/12077443:userdebug/dev-keys" &&
            context.packageName == "cn.levanll.inventory.next" &&
            (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            exactConfig(context.resources.configuration) &&
            listOf(path, File(path.path + "-wal"), File(path.path + "-shm"), File(path.path + "-journal")).none { it.exists() })

        val db = AppDatabase.get(context)
        val at = System.currentTimeMillis()
        val seeded = runBlocking(Dispatchers.IO) {
            db.withTransaction {
                val categories = db.categoryDao()
                val a = categories.insert(CategoryEntity(name = "QA-A", sort = 10, createdAt = at))
                val firstLeaf = categories.insert(CategoryEntity(name = "QA-A1", parentId = a, depth = 2, sort = 10, createdAt = at))
                val secondLeaf = categories.insert(CategoryEntity(name = "QA-A2", parentId = a, depth = 2, sort = 20, createdAt = at))
                val b = categories.insert(CategoryEntity(name = "QA-B", sort = 20, createdAt = at))
                suspend fun row(name: String, spec: String, category: Long, qty: Double = 1.0, deleted: Boolean = false): Long =
                    db.itemDao().insert(ItemEntity(name = name, spec = spec, quantity = qty,
                        categoryId = category, createdAt = at, updatedAt = at, deletedAt = if (deleted) at else null))
                val ids = (1..501).map { n ->
                    val spec = buildString {
                        append("window-all")
                        if (n <= 100) append(" window-exact100")
                        if (n <= 101) append(" window-exact101")
                        if (n <= 500) append(" window-exact500")
                    }
                    row("QA-Window-$n", spec, if (n <= 100) firstLeaf else secondLeaf)
                }
                val used = row("QA-Window-Zero", "window-all window-exact100 window-exact101 window-exact500",
                    firstLeaf, qty = 0.0)
                val deleted = row("QA-Window-Deleted", "window-all window-exact100 window-exact101 window-exact500",
                    firstLeaf, deleted = true)
                val other = row("QA-Window-Other", "window-all", b)
                Seed(a, b, firstLeaf, secondLeaf, ids, used, deleted, other)
            }
        }
        val ids = seeded.ids
        fun snapshot() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-window-ui", at) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            lateinit var originalActivity: MainActivity
            scenario.onActivity { activity ->
                check(exactConfig(activity.resources.configuration))
                originalActivity = activity
                vm = ViewModelProvider(activity)[MainViewModel::class.java]
            }
            fun ready(s: InventoryUiState, query: String, category: Long?, expected: List<Long>,
                      limit: Int, more: Boolean, exhausted: List<Long>): Boolean =
                s.keyword == query && s.selectedCat == category && s.ownsVisibleRows &&
                    !s.loading && !s.filterLoadFailed && s.requestedWindowLimit == limit &&
                    s.hasMoreInStockMatches == more && s.items.map { it.id } == expected &&
                    s.usedUp.map { it.id } == exhausted && s.inStockKinds == 502 &&
                    s.recent.isEmpty() && s.items.none { it.id == seeded.deleted || it.id == seeded.used }
            compose.waitUntil(20_000) {
                val s = vm.inventory.value
                ready(s, "", null, ids.take(100), 100, true, listOf(seeded.used)) &&
                    s.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                    s.expiredDialogShown && s.expiredOnLaunch.isEmpty() &&
                    vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable
            }
            val before = snapshot()
            runBlocking(Dispatchers.IO) {
                assertEquals(cn.levanll.inventory.data.db.SeedData.SEED_VERSION.toString(),
                    db.categoryDao().getMemo(cn.levanll.inventory.data.db.SeedData.KEY_SEED_VERSION))
                assertEquals(0, db.recordDao().listByItem(ids.first(), 10).size)
            }
            val editMatcher = hasSetTextAction()
            val vertical = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
            fun field(): SemanticsNodeInteraction {
                compose.onAllNodes(editMatcher).assertCountEquals(1)
                return compose.onNode(editMatcher)
            }
            fun awaitRows(query: String, category: Long?, expected: List<Long>, limit: Int, more: Boolean,
                          exhausted: List<Long> = listOf(seeded.used)) {
                compose.waitUntil(20_000) { ready(vm.inventory.value, query, category, expected, limit, more, exhausted) }
                assertEquals(query, field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            }
            fun imeVisible(): Boolean {
                var visible = false
                scenario.onActivity { activity ->
                    assertSame(originalActivity, activity)
                    assertSame(vm, ViewModelProvider(activity)[MainViewModel::class.java])
                    val insets = requireNotNull(activity.window.decorView.rootWindowInsets)
                    visible = insets.isVisible(WindowInsets.Type.ime())
                }
                return visible
            }
            // Search input is the semantic entry point, not an IME acceptance test.
            // Observe actual insets on the same Activity/VM. During one explicit search
            // edit or clear action, send at most one real Back, only after visible IME.
            // Neither a single hidden frame nor a fixed delay is acceptance.
            fun settleViewport() {
                compose.waitForIdle()
                val started = SystemClock.elapsedRealtime()
                val deadline = started + 8_000L
                val quietMillis = 1_200L
                var hiddenSince: Long? = null
                var backSent = false
                var hiddenAfterBack = false
                var reappearedAfterBack = false
                while (SystemClock.elapsedRealtime() < deadline) {
                    val now = SystemClock.elapsedRealtime()
                    if (imeVisible()) {
                        hiddenSince = null
                        if (!backSent) {
                            backSent = true
                            inst.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                            compose.waitForIdle()
                        } else if (hiddenAfterBack) {
                            reappearedAfterBack = true
                        }
                    } else {
                        if (backSent) hiddenAfterBack = true
                        val firstHidden = hiddenSince ?: now.also { hiddenSince = it }
                        if (now - firstHidden >= quietMillis) {
                            compose.waitForIdle()
                            if (SystemClock.elapsedRealtime() >= deadline) break
                            if (!imeVisible()) {
                                field().assertIsDisplayed()
                                return
                            }
                            hiddenSince = null
                            if (backSent) reappearedAfterBack = true
                        }
                    }
                    SystemClock.sleep(100)
                }
                val stage = when {
                    !backSent -> "INITIAL_HIDDEN_NOT_STABLE"
                    reappearedAfterBack -> "REAPPEARED_AFTER_BACK"
                    hiddenAfterBack -> "HIDDEN_AFTER_BACK_NOT_STABLE"
                    else -> "NEVER_HIDDEN_AFTER_BACK"
                }
                throw AssertionError("QA_WINDOW_UI_IME_STAGE=" + stage)
            }
            fun requireUnobscured(stage: String) {
                assertFalse("QA_WINDOW_UI_IME_STAGE=" + stage, imeVisible())
            }
            fun chip(label: String) {
                val matcher = hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
                val horizontal = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and
                    hasAnyDescendant(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                compose.onAllNodes(horizontal).assertCountEquals(1)
                compose.onNode(horizontal).performScrollToNode(matcher)
                compose.onAllNodes(matcher).assertCountEquals(1)
                touch(compose.onNode(matcher), "category chip")
                compose.onNode(matcher).assertIsSelected()
            }
            fun placeholder(zh: Boolean) {
                assertEquals("", field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                val expected = if (zh) "名称/规格/完整条码" else "Name/spec/full barcode"
                val text = hasText(expected) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
                compose.onAllNodes(text, useUnmergedTree = true).assertCountEquals(1)
                val node = compose.onNode(text, useUnmergedTree = true)
                val fieldBounds = visibleBounds(field(), "search field")
                val textBounds = visibleBounds(node, "search placeholder")
                assertTrue("placeholder fully inside actual search field", textBounds.left >= fieldBounds.left &&
                    textBounds.right <= fieldBounds.right && textBounds.top >= fieldBounds.top && textBounds.bottom <= fieldBounds.bottom)
                fullText(node, "search placeholder", expected)
            }
            fun top() {
                requireUnobscured("LATE_BEFORE_LIST_TOP")
                compose.onAllNodes(vertical).assertCountEquals(1)
                compose.onNode(vertical).performScrollToIndex(0)
                requireUnobscured("LATE_AFTER_LIST_TOP")
            }
            fun scrollTarget(matcher: SemanticsMatcher): SemanticsNodeInteraction {
                requireUnobscured("LATE_BEFORE_LIST_SCROLL")
                compose.onAllNodes(vertical).assertCountEquals(1)
                compose.onNode(vertical).performScrollToNode(matcher)
                compose.onAllNodes(matcher).assertCountEquals(1)
                requireUnobscured("LATE_AFTER_LIST_SCROLL")
                return compose.onNode(matcher)
            }
            fun search(query: String, expected: List<Long>, more: Boolean) {
                field().assertIsDisplayed().performTextReplacement(query)
                awaitRows(query, seeded.a, expected, 100, more)
                settleViewport()
                awaitRows(query, seeded.a, expected, 100, more)
                requireUnobscured("LATE_AFTER_SEARCH_SETTLE")
                top()
            }
            fun moreMatcher(zh: Boolean) = hasText(if (zh) "显示更多" else "Show more") and hasClickAction()
            fun statusText(zh: Boolean, count: Int, cap: Boolean): String =
                if (zh) {
                    if (cap) "已加载 ${count} 项有库存商品（显示上限）。读取时还有更多匹配项。请缩小搜索范围或分类筛选。"
                    else "已加载 ${count} 项有库存商品。读取时还有更多匹配项。"
                } else {
                    if (cap) "${count} in-stock entries loaded (limit). More matches found in that read. Refine search or category."
                    else "${count} in-stock entries loaded. More matches found in that read."
                }
            fun status(zh: Boolean, count: Int, cap: Boolean) {
                top()
                val label = statusText(zh, count, cap)
                val matcher = hasText(label)
                scrollTarget(matcher)
                val text = matcher and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
                compose.onAllNodes(text, useUnmergedTree = true).assertCountEquals(1)
                fullText(compose.onNode(text, useUnmergedTree = true), "window status", label)
                if (cap) compose.onAllNodes(moreMatcher(zh)).assertCountEquals(0)
            }
            fun noStatus(zh: Boolean) {
                top()
                compose.onAllNodes(moreMatcher(zh)).assertCountEquals(0)
                compose.onAllNodes(hasText(if (zh) "项有库存商品" else "in-stock entries loaded", substring = true)).assertCountEquals(0)
            }
            fun more(zh: Boolean, query: String, currentLimit: Int, total: Int) {
                status(zh, currentLimit, false)
                val matcher = moreMatcher(zh)
                val target = scrollTarget(matcher)
                val buttonBounds = visibleBounds(target.assertIsEnabled(), "Show more target", 48f)
                val label = if (zh) "显示更多" else "Show more"
                val text = hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
                compose.onAllNodes(text, useUnmergedTree = true).assertCountEquals(1)
                val textNode = compose.onNode(text, useUnmergedTree = true)
                val textBounds = visibleBounds(textNode, "Show more label")
                assertTrue(textBounds.left >= buttonBounds.left && textBounds.right <= buttonBounds.right &&
                    textBounds.top >= buttonBounds.top && textBounds.bottom <= buttonBounds.bottom)
                fullText(textNode, "Show more label", label)
                touch(target, "Show more actual pointer", 48f)
                val next = currentLimit + 100
                awaitRows(query, seeded.a, ids.take(minOf(total, next)), next, total > next)
            }
            fun collapse(zh: Boolean, leaf: Long, label: String) {
                if (leaf !in vm.inventory.value.collapsedRoots) {
                    val matcher = hasContentDescription(if (zh) "折叠 $label" else "Collapse $label") and hasClickAction()
                    touch(scrollTarget(matcher), "collapse synthetic group")
                    compose.waitUntil(10_000) { leaf in vm.inventory.value.collapsedRoots }
                }
            }
            fun active(id: Long, label: String) {
                assertTrue(vm.inventory.value.recent.isEmpty())
                scrollTarget(hasTestTag("physical-count.entry.$id")).assertIsDisplayed().assertHasClickAction()
                scrollTarget(hasText(label)).assertIsDisplayed()
            }
            fun usedUp(zh: Boolean) {
                val header = hasText(if (zh) "已用完 · 1 种" else "Used up · 1") and hasClickAction()
                val target = scrollTarget(header)
                if (!vm.inventory.value.usedUpExpanded) touch(target, "expand used-up")
                compose.waitUntil(10_000) { vm.inventory.value.usedUpExpanded }
                scrollTarget(hasTestTag("used-up.card.${seeded.used}")).assertIsDisplayed()
                scrollTarget(hasText("QA-Window-Zero") and hasAnyAncestor(hasTestTag("used-up.card.${seeded.used}"))).assertIsDisplayed()
            }
            fun tab(zh: Boolean, inventory: Boolean) {
                val name = if (inventory) { if (zh) "库存" else "Inventory" } else { if (zh) "统计" else "Stats" }
                val matcher = hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
                compose.onAllNodes(matcher).assertCountEquals(1)
                touch(compose.onNode(matcher), "actual bottom tab")
                compose.onNode(matcher).assertIsSelected()
            }
            fun priorityAndReturn(zh: Boolean, query: String) {
                status(zh, 100, false)
                val beforeDialog = vm.inventory.value
                touch(compose.onNodeWithTag("restock.open"), "actual Restock", 48f)
                compose.onNodeWithTag("restock.dialog").assertIsDisplayed()
                compose.waitUntil(10_000) {
                    val nodes = compose.onAllNodes(moreMatcher(zh)).fetchSemanticsNodes()
                    nodes.isEmpty() || (nodes.size == 1 &&
                        nodes.single().config.contains(SemanticsProperties.Disabled))
                }
                assertEquals(beforeDialog.requestedWindowLimit, vm.inventory.value.requestedWindowLimit)
                assertEquals(beforeDialog.items.map { it.id }, vm.inventory.value.items.map { it.id })
                touch(compose.onNodeWithTag("restock.close"), "close read-only Restock", 48f)
                compose.onNodeWithTag("restock.dialog").assertDoesNotExist()
                awaitRows(query, seeded.a, ids.take(100), 100, true)
                tab(zh, false)
                compose.onAllNodes(moreMatcher(zh)).assertCountEquals(0)
                tab(zh, true)
                awaitRows(query, seeded.a, ids.take(100), 100, true)
                status(zh, 100, false)
                // The JVM lifetime test invokes the genuinely stale owner explicitly.
                // Here real UI navigation and a fresh actual pointer are the evidence.
            }
            fun exercise(zh: Boolean) {
                placeholder(zh)
                chip("QA-A")
                awaitRows("", seeded.a, ids.take(100), 100, true)
                search("window-exact100", ids.take(100), false)
                noStatus(zh)
                search("window-exact101", ids.take(100), true)
                priorityAndReturn(zh, "window-exact101")
                collapse(zh, seeded.firstLeaf, "QA-A1")
                status(zh, 100, false) // Loaded prefix is independent of collapsed cards.
                more(zh, "window-exact101", 100, 101)
                noStatus(zh)
                // Reopen the second leaf if a previous locale collapsed it.
                if (seeded.secondLeaf in vm.inventory.value.collapsedRoots) {
                    val matcher = hasContentDescription(if (zh) "展开 QA-A2" else "Expand QA-A2") and hasClickAction()
                    touch(scrollTarget(matcher), "expand later synthetic group")
                    compose.waitUntil(10_000) { seeded.secondLeaf !in vm.inventory.value.collapsedRoots }
                }
                active(ids[100], "QA-Window-101")
                collapse(zh, seeded.secondLeaf, "QA-A2")
                usedUp(zh)
                search("window-all", ids.take(100), true)
                for (limit in listOf(100, 200, 300, 400)) more(zh, "window-all", limit, 501)
                status(zh, 500, true)
                assertFalse(vm.inventory.value.items.any { it.id == ids[500] })
                chip("QA-B")
                awaitRows("window-all", seeded.b, listOf(seeded.other), 100, false, emptyList())
                noStatus(zh)
                chip("QA-A")
                awaitRows("window-all", seeded.a, ids.take(100), 100, true)
                status(zh, 100, false)
                search("window-exact500", ids.take(100), true)
                for (limit in listOf(100, 200, 300, 400)) more(zh, "window-exact500", limit, 500)
                noStatus(zh)
                search("window-all", ids.take(100), true)
                status(zh, 100, false)
                val clear = hasContentDescription(if (zh) "清空" else "Clear") and hasClickAction()
                compose.onAllNodes(clear).assertCountEquals(1)
                touch(compose.onNode(clear), "clear filter", 48f)
                awaitRows("", seeded.a, ids.take(100), 100, true)
                settleViewport()
                chip(if (zh) "全部" else "All")
                awaitRows("", null, ids.take(100), 100, true)
                placeholder(zh)
                assertArrayEquals(before, snapshot())
            }
            check(I18n.lang == Lang.ZH)
            exercise(true)
            touch(compose.onNodeWithText("EN"), "language")
            compose.waitUntil(10_000) { I18n.lang == Lang.EN }
            exercise(false)
            touch(compose.onNodeWithText("中文"), "language")
            compose.waitUntil(10_000) { I18n.lang == Lang.ZH }
            assertArrayEquals(before, snapshot())
            runBlocking(Dispatchers.IO) {
                assertEquals(0, db.recordDao().listByItem(ids.first(), 10).size)
            }
        }
    }
}
