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
import cn.levanll.inventory.data.entity.BarcodeMemoEntity
import cn.levanll.inventory.data.entity.CategoryEntity
import cn.levanll.inventory.data.entity.ItemEntity
import cn.levanll.inventory.domain.recovery.RecoveryCapture
import cn.levanll.inventory.i18n.I18n
import cn.levanll.inventory.i18n.Lang
import cn.levanll.inventory.ui.LaunchExpiryDecision
import cn.levanll.inventory.ui.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** Actual Next Inventory search in a virgin private synthetic database; never a stock action. */
@OptIn(ExperimentalTestApi::class)
class InventoryBarcodeSearchActivityTest {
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



    @Test fun actualCompleteBarcodeAndLiteralSearchStayScopedAndReadOnlyBothLanguages() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val mode = InstrumentationRegistry.getArguments().getString("responsiveGeometryMode")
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
                val leaf = categories.insert(CategoryEntity(name = "QA-C", parentId = a, depth = 2, sort = 10, createdAt = at))
                val b = categories.insert(CategoryEntity(name = "QA-B", sort = 20, createdAt = at))
                suspend fun row(name: String, code: String? = null, spec: String = "", qty: Double = 1.0,
                    category: Long = leaf, deleted: Boolean = false): Long =
                    db.itemDao().insert(ItemEntity(name = name, spec = spec, barcode = code,
                        quantity = qty, categoryId = category, createdAt = at, updatedAt = at,
                        deletedAt = if (deleted) at else null))
                val first = row("QA-One", "00123")
                val second = row("QA-Two", "00123")
                val used = row("QA-Zero", "00123", qty = 0.0)
                val other = row("QA-Other", "00123", category = b)
                val near = row("QA-Near", "123")
                val name = row("QA-A%_!Name")
                val spec = row("QA-Spec", spec = "A%_!Value")
                val decoy = row("QA-Decoy", spec = "AXY!Value")
                row("QA-Removed", "00123", deleted = true)
                db.barcodeDao().insert(BarcodeMemoEntity(barcode = "MEMO-ONLY", name = "QA-Ghost", hitCount = 7, updatedAt = at))
                listOf(a, b, first, second, used, other, near, name, spec, decoy)
            }
        }
        val (a, b) = seeded
        val first = seeded[2]; val second = seeded[3]; val used = seeded[4]; val other = seeded[5]
        val near = seeded[6]; val name = seeded[7]; val spec = seeded[8]; val decoy = seeded[9]
        val allActive = setOf(first, second, other, near, name, spec, decoy)
        fun snapshot() = runBlocking(Dispatchers.IO) { RecoveryCapture(db).capture("synthetic-barcode-ui", at) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            lateinit var originalActivity: MainActivity
            scenario.onActivity { activity ->
                check(exactConfig(activity.resources.configuration))
                originalActivity = activity
                vm = ViewModelProvider(activity)[MainViewModel::class.java]
            }
            compose.waitUntil(20_000) {
                val inv = vm.inventory.value
                inv.ownsVisibleRows && !inv.loading && !inv.filterLoadFailed &&
                    inv.launchExpiryDecision == LaunchExpiryDecision.RESOLVED &&
                    inv.expiredDialogShown && inv.expiredOnLaunch.isEmpty() &&
                    inv.items.map { it.id }.toSet() == allActive &&
                    inv.usedUp.map { it.id } == listOf(used) && inv.recent.isEmpty() &&
                    vm.settings.value.consentLoaded && !vm.settings.value.updateChannelAvailable
            }
            val before = snapshot()
            runBlocking(Dispatchers.IO) {
                assertEquals(7, db.barcodeDao().get("MEMO-ONLY")!!.hitCount)
                assertEquals(cn.levanll.inventory.data.db.SeedData.SEED_VERSION.toString(),
                    db.categoryDao().getMemo(cn.levanll.inventory.data.db.SeedData.KEY_SEED_VERSION))
                assertEquals(0, db.recordDao().listByItem(first, 10).size)
            }
            val editMatcher = hasSetTextAction()
            val vertical = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
            fun field(): SemanticsNodeInteraction {
                compose.onAllNodes(editMatcher).assertCountEquals(1)
                return compose.onNode(editMatcher)
            }
            fun awaitRows(query: String, category: Long?, active: Set<Long>, exhausted: Set<Long>) {
                compose.waitUntil(15_000) {
                    val s = vm.inventory.value
                    s.keyword == query && s.selectedCat == category && s.ownsVisibleRows &&
                        !s.loading && !s.filterLoadFailed &&
                        s.items.map { it.id }.toSet() == active && s.items.size == active.size &&
                        s.usedUp.map { it.id }.toSet() == exhausted && s.usedUp.size == exhausted.size
                }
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
                throw AssertionError("QA_BARCODE_UI_IME_STAGE=" + stage)
            }
            fun requireUnobscured(stage: String) {
                assertFalse("QA_BARCODE_UI_IME_STAGE=" + stage, imeVisible())
            }
            fun search(query: String, category: Long?, active: Set<Long>, exhausted: Set<Long>) {
                field().assertIsDisplayed().performTextReplacement(query)
                awaitRows(query, category, active, exhausted)
                settleViewport()
                awaitRows(query, category, active, exhausted)
                requireUnobscured("LATE_AFTER_SEARCH_SETTLE")
            }
            fun scrollTarget(matcher: SemanticsMatcher): SemanticsNodeInteraction {
                requireUnobscured("LATE_BEFORE_LIST_SCROLL")
                compose.onAllNodes(vertical).assertCountEquals(1)
                compose.onNode(vertical).performScrollToNode(matcher)
                compose.onAllNodes(matcher).assertCountEquals(1)
                requireUnobscured("LATE_AFTER_LIST_SCROLL")
                return compose.onNode(matcher)
            }
            val activeNames = mapOf(first to "QA-One", second to "QA-Two", other to "QA-Other",
                near to "QA-Near", name to "QA-A%_!Name", spec to "QA-Spec", decoy to "QA-Decoy")
            fun active(id: Long) {
                assertTrue("Recent remains outside these list assertions", vm.inventory.value.recent.isEmpty())
                val tag = hasTestTag("physical-count.entry.$id")
                scrollTarget(tag).assertIsDisplayed().assertHasClickAction()
                scrollTarget(hasText(requireNotNull(activeNames[id]))).assertIsDisplayed()
            }
            fun usedUp(zh: Boolean) {
                val header = hasText(if (zh) "已用完 · 1 种" else "Used up · 1") and hasClickAction()
                val target = scrollTarget(header)
                if (!vm.inventory.value.usedUpExpanded) {
                    touch(target, "expand used-up")
                }
                compose.waitUntil(10_000) { vm.inventory.value.usedUpExpanded }
                scrollTarget(hasTestTag("used-up.card.$used")).assertIsDisplayed()
                scrollTarget(hasText("QA-Zero") and hasAnyAncestor(hasTestTag("used-up.card.$used"))).assertIsDisplayed()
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
                fullText(node, "barcode search placeholder", expected)
            }
            fun noResults(zh: Boolean) {
                requireUnobscured("LATE_BEFORE_EMPTY_VIEW")
                compose.onNodeWithText(if (zh) "没有可显示的商品。可调整搜索或分类。"
                    else "No items to display. Try changing the search or category.").assertIsDisplayed()
            }
            fun exercise(zh: Boolean) {
                placeholder(zh)
                search("00123", null, setOf(first, second, other), setOf(used))
                active(first); active(second); active(other); usedUp(zh)
                chip("QA-A")
                awaitRows("00123", a, setOf(first, second), setOf(used))
                active(first); active(second); usedUp(zh)
                // The category chips are not filtered by search. Move to the other
                // root and then restore All before exact other-keyword checks.
                chip("QA-B")
                awaitRows("00123", b, setOf(other), emptySet())
                active(other)
                chip(if (zh) "全部" else "All")
                awaitRows("00123", null, setOf(first, second, other), setOf(used))
                search("123", null, setOf(near), emptySet())
                active(near)
                search("MEMO-ONLY", null, emptySet(), emptySet())
                noResults(zh)
                search("0012", null, emptySet(), emptySet())
                noResults(zh)
                search("A%_!", null, setOf(name, spec), emptySet())
                active(name); active(spec)
                search("00123", null, setOf(first, second, other), setOf(used))
                search("123", null, setOf(near), emptySet())
                search("00123", null, setOf(first, second, other), setOf(used))
                val clear = hasContentDescription(if (zh) "清空" else "Clear") and hasClickAction()
                compose.onAllNodes(clear).assertCountEquals(1)
                touch(compose.onNode(clear), "clear filter", minDp = 48f)
                awaitRows("", null, allActive, setOf(used))
                settleViewport()
                awaitRows("", null, allActive, setOf(used))
                requireUnobscured("LATE_AFTER_CLEAR_SETTLE")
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
                assertEquals(7, db.barcodeDao().get("MEMO-ONLY")!!.hitCount)
                assertEquals(0, db.recordDao().listByItem(first, 10).size)
            }
        }
    }
}

